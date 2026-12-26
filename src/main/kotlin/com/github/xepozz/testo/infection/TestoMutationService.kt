package com.github.xepozz.testo.infection

import com.github.xepozz.testo.TestoBundle
import com.github.xepozz.testo.coverage.reapplyTestoCoverage
import com.github.xepozz.testo.php.TestoPhp
import com.github.xepozz.testo.php.TestoToolEnvironment
import com.github.xepozz.testo.php.TestoToolStaging
import com.github.xepozz.testo.launch.TestoConfiguration
import com.github.xepozz.testo.launch.TestoRunSelection
import com.github.xepozz.testo.runs.TestoRunManifest
import com.github.xepozz.testo.runs.TestoRunStore
import com.intellij.execution.ExecutionException
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.NioFiles
import com.intellij.util.text.DateFormatUtil
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/** The mutation runs of a project, by the archived Testo run each one mutates. */
@Service(Service.Level.PROJECT)
class TestoMutationService(private val project: Project) {
    private val runs = ConcurrentHashMap<Path, TestoMutationRun>()

    // Testo runs whose archive has been looked into for a mutation run, so a replay reads its files once.
    private val probed = ConcurrentHashMap.newKeySet<Path>()

    private val scoreCache = ConcurrentHashMap<Path, Map<String, MutationScore>>()

    private val coveringIndexes = ConcurrentHashMap<Path, TestoCoveringTestIndex>()

    init {
        // Before mutation runs moved into the run archive they lived here; nothing reads that any more.
        val legacy = Path.of(PathManager.getSystemPath(), "testo", "infection", project.locationHash)
        if (Files.isDirectory(legacy)) {
            ApplicationManager.getApplication().executeOnPooledThread { runCatching { NioFiles.deleteRecursively(legacy) } }
        }
    }

    /**
     * The latest mutation run of the Testo run archived at [sourceRunDir]. One from an earlier session is read back from
     * the archive in the background, so the first call for it answers null and a later one has it.
     */
    fun runFor(sourceRunDir: Path?): TestoMutationRun? {
        if (sourceRunDir == null) return null
        runs[sourceRunDir]?.let { return it }
        if (probed.add(sourceRunDir)) {
            ApplicationManager.getApplication().executeOnPooledThread {
                val latest = TestoMutationArchive.runs(sourceRunDir).lastOrNull() ?: return@executeOnPooledThread
                val loaded = TestoMutationArchive.load(sourceRunDir, latest) ?: return@executeOnPooledThread
                runs.putIfAbsent(sourceRunDir, loaded)
                // The history may have deleted the run, and forgotten it, while this read it.
                if (!Files.isDirectory(sourceRunDir)) runs.remove(sourceRunDir, loaded)
                TestoMutationEditorMarks.getInstance(project).refresh()
            }
        }
        return null
    }

    /** The *Mutations* window's selected tab, kept here because only the EDT may read the window. */
    @Volatile
    internal var selected: TestoMutationRun? = null

    /** The run the editor marks show: the *Mutations* window's selected tab, else the latest started. */
    fun current(): TestoMutationRun? = selected?.takeUnless { it.discarded } ?: runs.values.maxByOrNull { it.startedAt }

    /** Drops what is kept of the Testo runs archived at [sourceRunDirs], which are deleted, and the marks they drew. */
    internal fun forget(sourceRunDirs: Collection<Path>) {
        val gone = sourceRunDirs.map { it.toAbsolutePath().normalize() }
        fun isGone(dir: Path) = isUnder(dir, gone)
        runs.keys.removeIf(::isGone)
        probed.removeIf(::isGone)
        scoreCache.keys.removeIf(::isGone)
        // Keyed by the coverage-xml inside the run's archive, not by the run itself.
        coveringIndexes.keys.removeIf(::isGone)
        if (selected?.let { isGone(it.sourceRunDir) } == true) selected = null
        // A tab left open would make its run current again, and its Restart would write into the deleted archive.
        ApplicationManager.getApplication().invokeLater({ TestoMutationToolWindow.close(project, gone) }, project.disposed)
        TestoMutationEditorMarks.getInstance(project).refresh()
    }

    /** Whether a mutation run of the Testo run archived at [sourceRunDir] is going: its archive must stay. */
    fun isBusy(sourceRunDir: Path): Boolean {
        val dir = sourceRunDir.toAbsolutePath().normalize()
        return runs.entries.any { (key, run) -> run.isBusy && key.toAbsolutePath().normalize() == dir }
    }

    /** The mutation runs of the Testo run archived at [sourceRunDir], newest first. Reads the archive: not on the EDT. */
    internal fun history(sourceRunDir: Path): List<TestoMutationHistoryEntry> {
        val live = runs[sourceRunDir]
        val archived = TestoMutationArchive.runs(sourceRunDir)
            .filter { it != live?.workDir }
            .mapNotNull { dir -> TestoMutationArchive.summary(dir)?.let { TestoMutationHistoryEntry.of(dir, it) } }
        return mutationHistory(archived, live)
    }

    /** Brings up the mutation run archived in [dir]: its tab when one is open, else a new tab read from the archive. */
    internal fun open(sourceRunDir: Path, dir: Path, recipe: TestoMutationRecipe?) {
        if (TestoMutationToolWindow.select(project, dir)) return
        runs[sourceRunDir]?.takeIf { it.workDir == dir }?.let { return TestoMutationToolWindow.show(project, it) }
        ApplicationManager.getApplication().executeOnPooledThread {
            val run = TestoMutationArchive.load(sourceRunDir, dir) ?: return@executeOnPooledThread
            run.recipe = recipe
            ApplicationManager.getApplication().invokeLater({
                TestoMutationToolWindow.show(project, run, "${run.title} · ${DateFormatUtil.formatTimeWithSeconds(run.startedAt)}")
            }, project.disposed)
        }
    }

    /** Mutates the run just archived at [runDir] when its tests passed, else says why it does not. */
    internal fun startAfterRun(
        configuration: TestoConfiguration,
        runDir: Path,
        manifest: TestoRunManifest,
        optionsFrom: TestoConfiguration,
        environment: TestoToolEnvironment?,
    ) {
        when (val readiness = TestoInfectionReports.readiness(runDir, manifest)) {
            is TestoMutationReadiness.Ready -> ApplicationManager.getApplication().invokeLater({
                start(TestoMutationRecipe(configuration, runDir, readiness, optionsFrom, capturedEnvironment = environment))
            }, project.disposed)
            is TestoMutationReadiness.Missing -> if (!manifest.cancelled) {
                notify(TestoBundle.message("infection.finished", configuration.name), readiness.hint, NotificationType.INFORMATION)
            }
        }
    }

    /** Runs Infection over the reports of [recipe]'s Testo run. Call on the EDT. */
    internal fun start(recipe: TestoMutationRecipe) {
        val runDir = recipe.runDir
        val previous = runs[runDir]
        previous?.takeIf { it.isBusy }?.let { return TestoMutationToolWindow.show(project, it) }

        val workDir = TestoMutationArchive.newRunDir(runDir, System.currentTimeMillis())
        val options = recipe.options()
        val run = TestoMutationRun(recipe.title, runDir, workDir) { recipe.environment.toLocal(it) }
        run.recipe = recipe
        run.onDiscarded = { putBack(run, previous) }
        track(run)
        TestoMutationToolWindow.add(project, run)

        object : Task.Backgroundable(project, TestoBundle.message("infection.task.title", recipe.configuration.name), true) {
            override fun run(indicator: ProgressIndicator) {
                sweepStaging(recipe.environment)
                val lingering = lingeringReason(runDir, previous)
                val launch = TestoInfectionLaunch(recipe.ready, coveredSources(recipe), workDir, options)
                var failure: Exception? = null
                try {
                    launch.inputProtection = TestoMutationArchive.protectRunInputs(runDir, launch.workDir)
                    TestoMutationArchive.Recorder(launch.workDir).use { recorder ->
                        run.startedAt = System.currentTimeMillis()
                        val stream = TestoMutationStream(run, recorder::line, onFile = run::fingerprint)
                        val exitCode = execute(recipe.environment, run, launch, stream, recorder, indicator) { run.stopRequested }
                        TestoInfectionHtmlReport.clean(launch.htmlReport)
                        run.finish(exitCode)
                    }
                } catch (e: ProcessCanceledException) {
                    run.stop()
                    if (run.isRunning) run.finish(null)
                    throw e
                } catch (e: Exception) {
                    failure = e
                    run.startError = e.message ?: e.javaClass.simpleName
                    run.appendLog(withLingering(run.startError.orEmpty(), lingering))
                    if (run.isRunning) run.finish(null)
                } finally {
                    val fate = run.fate()
                    val cause = failure?.takeUnless { it is ExecutionException }
                    if (fate != MutationRunFate.KEEP) {
                        thisLogger().warn("Mutation testing of ${recipe.title} failed: ${run.failureDetail()}\n${run.log().takeLast(LOGGED_OUTPUT)}", cause)
                    } else if (cause != null) {
                        thisLogger().warn("Mutation testing of ${recipe.title} failed", cause)
                    }
                    if (fate != MutationRunFate.DISCARD) {
                        runCatching {
                            TestoMutationArchive.writeSummary(launch.workDir, run)
                            if (fate == MutationRunFate.KEEP) TestoMutationArchive.prune(runDir)
                        }.onFailure { thisLogger().warn("Could not save mutation run", it) }
                    }
                    release(launch)
                    if (fate == MutationRunFate.DISCARD) run.discard()
                }
                if (!run.discarded) scored(runDir)
                when {
                    run.failed -> notify(run, failedContent(run, lingering), NotificationType.ERROR)
                    failure != null -> notify(run, withLingering(run.startError.orEmpty(), lingering), NotificationType.ERROR)
                    else -> notifyFinished(run)
                }
            }
        }.queue()
    }

    // A discarded run never happened: the run it replaced is the latest again, else the archive's is read back.
    private fun putBack(failed: TestoMutationRun, previous: TestoMutationRun?) {
        val dir = failed.sourceRunDir
        val back = previous?.takeUnless { it.discarded }
        val replaced = if (back != null) runs.replace(dir, failed, back) else runs.remove(dir, failed)
        if (!replaced) return
        if (back == null) probed.remove(dir)
        TestoMutationEditorMarks.getInstance(project).refresh()
    }

    /**
     * Why an earlier mutation process of [sourceRunDir] may still be alive, if one may: [previous] still holds one it could
     * not stop, or a summary from an earlier session says so. Reads summaries: not on the EDT.
     */
    private fun lingeringReason(sourceRunDir: Path, previous: TestoMutationRun?): String? =
        previous?.takeIf { it.holdsProcess }?.unconfirmedReason
            ?: runCatching { TestoMutationArchive.unconfirmedRun(sourceRunDir)?.let(TestoMutationArchive::summary)?.unconfirmedReason }
                .getOrNull()

    private fun withLingering(message: String, lingering: String?): String =
        lingering?.let { "$message\n${TestoBundle.message("infection.error.mayLinger", it)}" } ?: message

    /**
     * Every file the mutation runs of the Testo run at [sourceRunDir] have judged, by host path, each by the run that did
     * so last. Read from their summaries once, then again after each mutation run or rerun of it.
     */
    fun scores(sourceRunDir: Path): Map<String, MutationScore> =
        scoreCache.getOrPut(sourceRunDir) { runCatching { TestoMutationArchive.scores(sourceRunDir) }.getOrDefault(emptyMap()) }

    // The Coverage view builds its columns once: a view on this run is built again for the MSI column to appear.
    private fun scored(sourceRunDir: Path) {
        scoreCache.remove(sourceRunDir)
        ApplicationManager.getApplication().invokeLater({ reapplyTestoCoverage(project, sourceRunDir) }, project.disposed)
    }

    /** The tests that ran over [mutant]'s code and the ones that failed on it. Reads the run's coverage: not on the EDT. */
    internal fun testsOf(run: TestoMutationRun, mutant: Mutant): TestoMutantTests {
        val covering = mutant.lines?.let { lines -> coveringIndex(run)?.covering(mutant.file.path, lines) }.orEmpty()
        return TestoMutantTests(covering, TestoMutantTests.killing(mutant.output))
    }

    private fun coveringIndex(run: TestoMutationRun): TestoCoveringTestIndex? {
        val coverage = run.recipe?.ready?.coverageXml
            ?: (TestoInfectionReports.readiness(run.sourceRunDir, TestoRunStore.getInstance(project).readManifest(run.sourceRunDir))
                as? TestoMutationReadiness.Ready)?.coverageXml
            ?: return null
        if (coveringIndexes.size >= MAX_RUNS) coveringIndexes.clear()
        return coveringIndexes.getOrPut(coverage) { TestoCoveringTestIndex(coverage) }
    }

    /** Makes [run] the latest of its Testo run, the one [runFor] and [current] answer. */
    internal fun track(run: TestoMutationRun) {
        if (runs.size >= MAX_RUNS) {
            runs.entries.filter { !it.value.isBusy && it.key != run.sourceRunDir }.minByOrNull { it.value.startedAt }?.let {
                runs.remove(it.key)
                probed.remove(it.key)
            }
        }
        runs[run.sourceRunDir] = run
        TestoMutationEditorMarks.getInstance(project).refresh()
    }

    fun restart(run: TestoMutationRun) {
        run.recipe?.let(::start)
    }

    /**
     * Runs Infection again on [mutants] and updates them in place: a sub-run of [run], kept in its archive beside it,
     * one process per [rerunUnits] entry. Call on the EDT.
     */
    fun rerun(run: TestoMutationRun, mutants: List<Mutant>) {
        val recipe = run.recipe ?: return
        val targets = mutants.distinct().filter { it.finished }
        // A rerun writes into this run's single process slot: it would drop a process whose stop went unconfirmed.
        if (run.holdsProcess || targets.isEmpty()) return
        val lingering = run.unconfirmedReason
        val before = targets.associateWith { it.status to it.previousStatus }
        targets.forEach { mutant ->
            mutant.previousStatus = mutant.status
            mutant.status = null
            mutant.finished = false
            mutant.rerunning = true
        }
        run.rerunStopRequested = false
        run.rerunning = true
        run.changed()

        object : Task.Backgroundable(project, TestoBundle.message("infection.rerun.task", targets.size.toString(), run.title), true) {
            override fun run(indicator: ProgressIndicator) {
                sweepStaging(recipe.environment)
                var failure: String? = null
                try {
                    val sources = coveredSources(recipe)
                    val options = recipe.options()
                    val wholeFiles = options.filter != null || options.scope != TestoRunSelection.INFECTION_SCOPE_GIT_LINES
                    val units = rerunUnits(targets, wholeFiles)
                    indicator.isIndeterminate = false
                    for ((index, unit) in units.withIndex()) {
                        if (indicator.isCanceled) run.stop()
                        if (run.rerunStopRequested) break
                        indicator.fraction = index.toDouble() / units.size
                        val (unitOptions, unitTargets) = when (unit) {
                            is RerunUnit.One -> {
                                indicator.text2 = "${unit.mutant.mutator} · ${unit.mutant.file.name}"
                                options.copy(mutantId = unit.mutant.hash, mutantFile = sourceOf(unit.mutant.file.path, sources)) to listOf(unit.mutant)
                            }
                            is RerunUnit.File -> {
                                indicator.text2 = unit.file.name
                                options.copy(filter = TestoInfectionArguments.pathFilter(unit.file.path)) to unit.file.mutants
                            }
                        }
                        // Infection that fails once fails the same way for every other unit.
                        failure = rerunOne(recipe, run, unitOptions, unitTargets, sources, indicator) ?: continue
                        run.appendLog(withLingering(failure, lingering))
                        break
                    }
                } catch (e: ProcessCanceledException) {
                    run.stop()
                    throw e
                } catch (e: Exception) {
                    thisLogger().warn("Rerunning mutants of ${run.title} failed", e)
                    failure = e.message ?: e.javaClass.simpleName
                    run.appendLog(withLingering(failure, lingering))
                } finally {
                    // A mutant no process reported keeps what it had: stopped before its turn, or its code changed and
                    // Infection gave it another ID.
                    val missing = targets.filter { !it.finished }
                    missing.forEach { mutant ->
                        val (status, previous) = before.getValue(mutant)
                        mutant.status = status
                        mutant.previousStatus = previous
                        mutant.finished = true
                    }
                    targets.forEach { it.rerunning = false }
                    run.rerunning = false
                    if (run.pendingTool == null) run.stopper = null
                    val rescored = (targets - missing.toSet()).mapTo(HashSet()) { it.file.path }
                    runCatching { TestoMutationArchive.writeSummary(run.workDir, run, rescored) }
                        .onFailure { thisLogger().warn("Could not update the summary of ${run.workDir}", it) }
                    run.changed()
                    scored(run.sourceRunDir)
                    if (failure != null) notifyRerunFailed(run, targets - missing.toSet(), failure, lingering)
                    else notifyRerun(run, targets - missing.toSet(), missing.size)
                }
            }
        }.queue()
    }

    /** Reruns [targets] in one process. Null when it answered; else why not, its directory discarded. */
    private fun rerunOne(
        recipe: TestoMutationRecipe,
        run: TestoMutationRun,
        options: TestoInfectionOptions,
        targets: List<Mutant>,
        sources: List<String>,
        indicator: ProgressIndicator,
    ): String? {
        val dir = TestoMutationArchive.newRerunDir(run.workDir, System.currentTimeMillis())
        val launch = TestoInfectionLaunch(recipe.ready, sources, dir, options, withHtml = false)
        val logFrom = run.log().length
        var exitCode: Int? = null
        var error: Exception? = null
        try {
            launch.inputProtection = TestoMutationArchive.protectRunInputs(run.sourceRunDir, dir)
            TestoMutationArchive.Recorder(dir).use { recorder ->
                val stream = TestoMutationStream(run, recorder::line, rerun = true)
                exitCode = execute(recipe.environment, run, launch, stream, recorder, indicator) { run.rerunStopRequested }
            }
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            error = e
        } finally {
            release(launch)
        }
        if (!isFailedRerun(run.rerunStopRequested, exitCode, targets.count { it.finished })) {
            error?.let { e ->
                if (e !is ExecutionException) thisLogger().warn("Rerunning mutants of ${run.title} failed", e)
                run.appendLog(e.message ?: e.javaClass.simpleName)
            }
            return null
        }
        val reason = error?.let { it.message ?: it.javaClass.simpleName }
            ?: TestoBundle.message("infection.failed.exitCode", exitCode?.toString() ?: "–")
        thisLogger().warn("Rerunning mutants of ${run.title} failed: $reason\n${run.log().substring(logFrom).takeLast(LOGGED_OUTPUT)}",
            error?.takeUnless { it is ExecutionException })
        TestoMutationArchive.discard(dir)
        return reason
    }

    private fun coveredSources(recipe: TestoMutationRecipe): List<String> =
        runCatching { TestoInfectionReports.coveredSourceFiles(recipe.ready.coverageXml) }
            .onFailure { thisLogger().warn("Could not read the covered sources of ${recipe.ready.coverageXml}", it) }
            .getOrDefault(emptyList())

    // A copy's own launch deletes it; one an earlier session left behind waits as long as an incomplete archived run.
    private fun sweepStaging(environment: TestoToolEnvironment) {
        val roots = TestoToolStaging.roots(project.basePath, environment.workingDirectory)
        runCatching { TestoToolStaging.sweep(roots, System.currentTimeMillis(), TestoRunStore.INCOMPLETE_GRACE_MS) }
            .onFailure { thisLogger().warn("Could not sweep the staging copies under $roots", it) }
    }

    private fun release(launch: TestoInfectionLaunch) {
        // A copy of the Testo run's own reports, which the archive already has.
        val cleanup: () -> Unit = {
            try {
                runCatching { NioFiles.deleteRecursively(launch.coverageDir) }
                    .onFailure { thisLogger().warn("Could not release mutation inputs", it) }
            } finally {
                launch.inputProtection?.close()
                launch.inputProtection = null
            }
        }
        val prepared = launch.prepared
        if (prepared == null) cleanup()
        else {
            prepared.afterRelease(cleanup)
            prepared.close()
        }
    }

    /** Runs one Infection process to its end, feeding [stream]. Returns its exit code. */
    private fun execute(
        environment: TestoToolEnvironment,
        run: TestoMutationRun,
        launch: TestoInfectionLaunch,
        stream: TestoMutationStream,
        recorder: TestoMutationArchive.Recorder,
        indicator: ProgressIndicator,
        stopped: () -> Boolean,
    ): Int {
        val prepared = TestoInfectionCommand.create(environment, launch)
        val exitCode = executeToolProcess(prepared, run, stream, indicator, stopped, recorder::line)
        TestoMutationArchive.applyTextLog(launch.textLog, run)
        return exitCode
    }

    private fun notifyRerun(run: TestoMutationRun, rerun: List<Mutant>, missing: Int) {
        val content = buildList {
            rerunScore(rerun)?.let(::add)
            when {
                run.rerunStopRequested -> add(TestoBundle.message("infection.finished.stopped"))
                missing > 0 -> add(TestoBundle.message("infection.rerun.notFound", missing.toString()))
            }
        }.joinToString("\n")
        val type = if (missing > 0 && !run.rerunStopRequested) NotificationType.WARNING else NotificationType.INFORMATION
        notify(run, content, type)
    }

    private fun notifyRerunFailed(run: TestoMutationRun, rerun: List<Mutant>, reason: String, lingering: String?) {
        val content = listOfNotNull(
            rerunScore(rerun),
            withLingering(TestoBundle.message("infection.rerun.failed", reason.trimEnd().trimEnd('.')), lingering),
        ).joinToString("\n")
        notify(run, content, NotificationType.ERROR)
    }

    private fun rerunScore(rerun: List<Mutant>): String? = rerun.takeIf { it.isNotEmpty() }?.let {
        val killed = it.count { mutant -> mutant.status?.isDefeated == true }
        val escaped = it.count { mutant -> mutant.status == MutantStatus.ESCAPED }
        TestoBundle.message("infection.rerun.finished", killed.toString(), escaped.toString(), it.size.toString())
    }

    private fun notifyFinished(run: TestoMutationRun) {
        val score = run.score()
        val content = if (run.stopRequested) TestoBundle.message("infection.finished.stopped")
        else TestoBundle.message("infection.finished.score", score.msi?.toString() ?: "–", score.escaped.toString(), run.mutants.size.toString())
        notify(run, content, NotificationType.INFORMATION)
    }

    private fun failedContent(run: TestoMutationRun, lingering: String?): String = listOfNotNull(
        withLingering(run.failureDetail(), lingering),
        TestoBundle.message("infection.failed.notKept").takeIf { run.discarded },
    ).joinToString("\n")

    private fun notify(title: String, content: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater({
            NotificationGroupManager.getInstance().getNotificationGroup("Testo").createNotification(title, content, type).notify(project)
        }, project.disposed)
    }

    private fun notify(run: TestoMutationRun, content: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            val notification = NotificationGroupManager.getInstance().getNotificationGroup("Testo")
                .createNotification(TestoBundle.message("infection.finished", run.title), content, type)
                .addAction(object : DumbAwareAction(TestoBundle.message("infection.show")) {
                    override fun actionPerformed(e: AnActionEvent) = TestoMutationToolWindow.show(project, run)
                })
            if (Files.isRegularFile(run.htmlReport)) {
                notification.addAction(object : DumbAwareAction(TestoBundle.message("infection.report.open")) {
                    override fun actionPerformed(e: AnActionEvent) = TestoMutationToolWindow.openReport(project, run)
                })
            }
            notification.notify(project)
        }
    }

    companion object {
        private const val MAX_RUNS = 10
        private const val LOGGED_OUTPUT = 4000

        fun getInstance(project: Project): TestoMutationService = project.service()
    }
}

/** What a mutation run is started from, so it can be started again or have its mutants rerun. */
internal class TestoMutationRecipe(
    val configuration: TestoConfiguration,
    /** The archived Testo run whose reports are mutated. */
    val runDir: Path,
    val ready: TestoMutationReadiness.Ready,
    /** Where the Infection options live: the saved configuration, which the tab's may only be a copy of. */
    val optionsFrom: TestoConfiguration,
    /** The file or directory the run is narrowed to, as [TestoInfectionArguments.pathFilter] spells it for Infection. */
    val filter: String? = null,
    /** What [filter] names, for the tab. */
    val scopeName: String? = null,
    capturedEnvironment: TestoToolEnvironment? = null,
) {
    val environment: TestoToolEnvironment by lazy {
        capturedEnvironment ?: TestoPhp.getInstance().toolEnvironment(configuration)
    }
    val title: String get() = scopeName?.let { "${configuration.name} · $it" } ?: configuration.name

    /** Read at each start, so an option changed since the first run applies to the next. */
    fun options(): TestoInfectionOptions = TestoInfectionOptions.of(optionsFrom.selection).copy(filter = filter)
}

internal sealed interface RerunUnit {
    class One(val mutant: Mutant) : RerunUnit

    class File(val file: MutatedFile) : RerunUnit
}

/**
 * The processes that rerun [targets]. `--id` takes a single ID, so each mutant is one of its own, unless it is one of
 * several targets that make up a whole file: those are one process over the file. Not with [wholeFiles] off, for
 * `--git-diff-lines` replaces the filter with the changed files and would mutate every line of them.
 */
internal fun rerunUnits(targets: List<Mutant>, wholeFiles: Boolean): List<RerunUnit> {
    val wanted = targets.toSet()
    return targets.groupBy { it.file }.flatMap { (file, mutants) ->
        if (wholeFiles && mutants.size > 1 && file.mutants.all { it in wanted }) listOf(RerunUnit.File(file))
        else mutants.map(RerunUnit::One)
    }
}

/** Whether [path] is one of [dirs], given absolute and normalized, or lies inside one. */
internal fun isUnder(path: Path, dirs: Collection<Path>): Boolean {
    val normalized = path.toAbsolutePath().normalize()
    return dirs.any(normalized::startsWith)
}

/** The coverage's spelling of [path], a mutated file as the interpreter sees it: the source it ends with. */
internal fun sourceOf(path: String, sources: List<String>): String? {
    val normalized = path.replace('\\', '/')
    return sources.filter { normalized == it || normalized.endsWith("/$it") }.maxByOrNull { it.length }
}

/**
 * A file or directory picked on the host as the coverage spells it: a file's source, a directory with a trailing
 * slash, found through a covered file under it. Empty when the directory holds the whole
 * coverage, null when nothing under it is covered.
 */
internal fun mutationFilterFor(selected: String, directory: Boolean, coveredFiles: Collection<String>, sources: List<String>): String? {
    val path = selected.replace('\\', '/').trimEnd('/')
    if (!directory) return sourceOf(path, sources)
    val prefix = "$path/"
    for (covered in coveredFiles) {
        val file = covered.replace('\\', '/')
        if (!file.startsWith(prefix)) continue
        val source = sourceOf(file, sources) ?: continue
        val root = file.removeSuffix(source)
        return if (prefix.length > root.length) prefix.removePrefix(root) else ""
    }
    return null
}
