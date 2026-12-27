package com.github.xepozz.testo.tests

import com.github.xepozz.testo.TestoBundle
import com.github.xepozz.testo.launch.TestoReportLocation
import com.github.xepozz.testo.php.TestoPathMapping
import com.github.xepozz.testo.php.TestoPhp
import com.github.xepozz.testo.tests.actions.TestoEditConfigurationAction
import com.github.xepozz.testo.tests.console.ChannelOutputStore
import com.github.xepozz.testo.tests.console.LogLevelFilter
import com.github.xepozz.testo.tests.console.TestoMetadataStore
import com.github.xepozz.testo.tests.console.TestoNodeIndex
import com.github.xepozz.testo.tests.console.TestoOutputToGeneralEventsConverter
import com.github.xepozz.testo.tests.console.TestoProgressAction
import com.github.xepozz.testo.tests.console.TestoReportStore
import com.github.xepozz.testo.tests.console.TestoReportsAction
import com.github.xepozz.testo.tests.console.TestoRunTimings
import com.github.xepozz.testo.tests.console.TestoStatusStore
import com.github.xepozz.testo.tests.console.TestoTargetStore
import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.SMCustomMessagesParsing
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.Constraints
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.pom.Navigatable
import javax.swing.JComponent

/**
 * [paths] take the paths a run reports back to this machine; [testLocator] finds a results-tree node's source. Both
 * come from the PHP implementation the configuration runs on.
 */
class TestoConsoleProperties(
    config: RunConfiguration,
    executor: Executor,
    val paths: TestoPathMapping,
    private val testLocator: SMTestLocator,
) : SMTRunnerConsoleProperties(config, TestoBundle.message("testo.local.run.display.name"), executor),
    SMCustomMessagesParsing {

    val channelStore = ChannelOutputStore()

    val metadataStore = TestoMetadataStore()

    val levelFilter = LogLevelFilter()

    // What ties a tree node back to the protocol node it came from; every store below is keyed by that node's id.
    val nodeIndex = TestoNodeIndex()

    val statusStore = TestoStatusStore(nodeIndex)

    val runTimings = TestoRunTimings()

    val targetStore = TestoTargetStore(nodeIndex)

    val reportStore = TestoReportStore()

    val progressAction = TestoProgressAction()

    // The run being archived (runs.TestoRunStore) — created lazily by the converter on the first output chunk,
    // finalized by TestoRunArchiver on process termination. Null on replays and before any output.
    @Volatile
    var recording: com.github.xepozz.testo.runs.TestoRunRecording? = null

    /** True on a replayed archive: the converter must not re-record the stream, the archiver must not re-archive it. */
    var replayMode = false

    // The process command line, as the console header shows it. Captured when the channel tabs are installed (the one
    // place holding the ProcessHandler) and archived, so a replay can reprint the header of the run it replays.
    @Volatile
    var commandLine: String? = null

    // A replay's console answers this profile as its "configuration". The platform's addToHistory saves a run into its
    // own history only for a real RunConfiguration — the throwaway configuration a replay is built on must stay hidden,
    // or every replay would spawn a new platform-history entry (and re-write per-test states).
    var replayProfile: com.intellij.execution.configurations.RunProfile? = null

    @Volatile
    var workingDirectory: String? = null

    /** The snapshot captured when this tab's Testo process was prepared; absent on an imported archive. */
    var toolEnvironment: com.github.xepozz.testo.php.TestoToolEnvironment? = null

    @Volatile
    var testoVersion: String? = null

    // Nodes the stream opened and has not closed yet. Any left at the end mean the run was cut short, which is how a
    // debug session's Stop shows: it destroys the process without the platform's stop-requested mark.
    internal val unfinishedNodes: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // The coverage report files each `--coverage-*` flag of this run points at, set by the Coverage runner. They win
    // the one-per-format dedup — over a report a testo.php writer put somewhere the IDE does not control.
    @Volatile
    var coverageFlagPaths: List<java.nio.file.Path> = emptyList()

    // The reports this run's own flags point at. Testo announces each under its interpreter-side path, which the
    // interpreter's mappings may not cover.
    @Volatile
    internal var reportTargets: List<TestoReportLocation> = emptyList()

    /** Called on a pooled thread once this run's archive is complete; the Mutation executor mutates from there. */
    @Volatile
    internal var afterArchive: ((runDir: java.nio.file.Path, manifest: com.github.xepozz.testo.runs.TestoRunManifest) -> Unit)? = null

    /** An announced report path as a local one; the PHP plugin's mapper may throw over a path it does not know. */
    fun reportLocalPath(path: String): String? =
        TestoReportLocation.localPathOf(path, reportTargets) ?: paths.toLocalPath(path)

    // Once per run, whoever needs the reports first: a caller arriving mid-download waits for it.
    private val reportsCopied = lazy { reportTargets.forEach { it.copyToLocal(project) } }

    /** Brings reports an SSH interpreter wrote remotely to their local paths. Blocking; off the EDT. */
    fun copyReportsToLocal() = reportsCopied.value

    // Replay only: a metadata image/artifact's original value → the archived copy's local absolute path. Empty on a
    // live run (the files are still at their original paths); the channel UI consults this before the deployment mapper.
    @Volatile
    var metadataArtifactPaths: Map<String, String> = emptyMap()

    // getLocalPath, not getLocalFile: the report was written moments ago and the VFS may not know the file yet.
    val reportsAction =
        TestoReportsAction(
            reportStore,
            project,
            { workingDirectory ?: project.basePath },
            { path -> reportLocalPath(path) },
            { currentRunDir() },
        ) { com.github.xepozz.testo.infection.TestoMutationCell(this) }

    // Guards the channel-tab install: set once whoever wires the tabs first (the run-path ExecutionListener or the
    // debug runner, which installs them directly), so the other side is a no-op instead of a double install.
    var channelsInstalled = false

    override fun getConfiguration(): com.intellij.execution.configurations.RunProfile =
        replayProfile ?: super.getConfiguration()

    /** The configuration this tab's run was started with: the archived one on a history tab, the live one otherwise. */
    fun runConfiguration(): RunConfiguration? =
        (replayProfile as? com.github.xepozz.testo.runs.TestoRunReplayProfile)?.testoConfiguration
            ?: super.getConfiguration() as? RunConfiguration

    // The platform puts these into the ⋮ menu's *Test Runner Settings* submenu: the only part of that menu it opens.
    override fun appendAdditionalActions(
        actionGroup: DefaultActionGroup,
        parent: JComponent,
        target: TestConsoleProperties,
    ) {
        actionGroup.add(Separator.getInstance(), Constraints.FIRST)
        actionGroup.add(TestoEditConfigurationAction(this), Constraints.FIRST)
        super.appendAdditionalActions(actionGroup, parent, target)
    }

    /** The archive this tab stands for: the one a history tab replays, or the one a live run is recorded into. */
    fun currentRunDir(): java.nio.file.Path? =
        (replayProfile as? com.github.xepozz.testo.runs.TestoRunReplayProfile)?.runDir ?: recording?.dir

    override fun createTestEventsConverter(
        testFrameworkName: String,
        consoleProperties: TestConsoleProperties,
    ): OutputToGeneralTestEventsConverter =
        TestoOutputToGeneralEventsConverter(
            testFrameworkName,
            consoleProperties,
            channelStore,
            metadataStore,
            statusStore,
            runTimings,
            targetStore,
            nodeIndex,
            reportStore,
        )

    override fun getTestStackTraceParser(url: String, proxy: SMTestProxy, project: Project) =
        TestoStackTraceParser.parse(url, proxy.stacktrace, proxy.errorMessage, paths, project)

    override fun getTestLocator() = testLocator

    override fun getErrorNavigatable(location: Location<*>, stacktrace: String): Navigatable? {
        val dataSet = TestoPhp.getInstance().dataSetNavigatable(location)
        if (dataSet != null) {
            return dataSet
        } else {
            val reversedStackTrace = StringUtil.splitByLinesKeepSeparators(stacktrace)
                .reversed()
                .filter { it.isNotEmpty() }
                .joinToString("")
            return super.getErrorNavigatable(location, reversedStackTrace)
        }
    }

    override fun isPrintTestingStartedTime() = true

    override fun isIdBasedTestTree() = true

    // Our own actions on the test results toolbar's visible row. Added here (rather than via appendAdditionalActions,
    // which the platform routes into the gear submenu) they land among the primary actions at construction time — so
    // they survive the snapshot that RunTab merges into the run tab's toolbar, and show in the standalone debug
    // console toolbar too.
    public override fun createImportActions(): Array<com.intellij.openapi.actionSystem.AnAction> =
        arrayOf(
            // Laid out from the right edge inwards: listed first = furthest right.
            com.github.xepozz.testo.runs.TestoReplayGroup(project, this),
            // Deliberately not super's: that array is where the platform's own "Test History" comes from, and its
            // entries open a saved XML through the import machinery — a console that is none of ours.
            com.github.xepozz.testo.runs.TestoRunHistoryGroup(project, this),
            com.intellij.openapi.actionSystem.Separator.getInstance(),
            // The platform's own pair is stuck in the overflow group and cannot be moved (see TestoTreeToolbarActions).
            com.github.xepozz.testo.tests.console.TestoTreeCollapseAction(),
            com.github.xepozz.testo.tests.console.TestoTreeExpandAction(),
            reportsAction,
            progressAction,
        )
}
