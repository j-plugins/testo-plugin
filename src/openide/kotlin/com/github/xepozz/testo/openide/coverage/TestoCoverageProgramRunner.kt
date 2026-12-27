package com.github.xepozz.testo.openide.coverage

import com.github.xepozz.testo.coverage.autoApplyCoverage
import com.github.xepozz.testo.coverage.flagLocalDataFiles
import com.github.xepozz.testo.coverage.format.CoverageFormat
import com.github.xepozz.testo.launch.TestoConfiguration
import com.github.xepozz.testo.launch.TestoCoverageArguments
import com.github.xepozz.testo.launch.TestoCoverageDriver
import com.github.xepozz.testo.launch.TestoCoverageExtensionCheck
import com.github.xepozz.testo.launch.TestoCoverageExtensions
import com.github.xepozz.testo.launch.TestoRunSelection
import com.github.xepozz.testo.launch.TestoTurbocov
import com.github.xepozz.testo.openide.tests.run.TestoLaunch
import com.github.xepozz.testo.openide.tests.run.TestoRunConfiguration
import com.github.xepozz.testo.openide.tests.run.TestoRunState
import com.github.xepozz.testo.openide.tests.run.inBackgroundThenOnEdt
import com.github.xepozz.testo.openide.tests.run.terminateAbandoned
import com.github.xepozz.testo.openide.tests.run.testoConfigurationOf
import com.github.xepozz.testo.tests.TestoConsoleProperties
import com.intellij.coverage.CoverageRunnerData
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.ConfigurationInfoProvider
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.ParametersList
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.configurations.coverage.CoverageEnabledConfiguration
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.runners.AsyncProgramRunner
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.RunContentBuilder
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.util.PathUtil
import org.jetbrains.concurrency.Promise
import ru.openide.openphp.settings.launch.PhpModuleProbeFailureKind
import ru.openide.openphp.settings.launch.PhpModuleProbeResult
import java.io.File
import java.nio.file.Path

/**
 * Runs a Testo configuration under the Coverage executor, for Testo's own coverage engine. The reports go where the
 * IDE manages them, made visible to the launch environment; once the process ends, every report is loaded and merged
 * by the core.
 */
open class TestoCoverageProgramRunner : AsyncProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = "TestoCoverageRunner"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == TestoConfiguration.COVERAGE_EXECUTOR_ID && testoConfigurationOf(profile) != null

    // The Coverage executor threads the runner settings through CoverageRunnerData.
    override fun createConfigurationData(settingsProvider: ConfigurationInfoProvider): RunnerSettings = CoverageRunnerData()

    override fun execute(environment: ExecutionEnvironment, state: RunProfileState): Promise<RunContentDescriptor?> {
        FileDocumentManager.getInstance().saveAllDocuments()
        val configuration = testoConfigurationOf(environment.runProfile)?.let(::configurationForRun)
            ?: throw ExecutionException("Not a Testo run configuration: ${environment.runProfile.name}")
        val localCoverage = CoverageEnabledConfiguration.getOrCreate(configuration).coverageFilePath
        return inBackgroundThenOnEdt(
            prepare = { prepare(configuration, localCoverage) },
            show = { covered -> show(configuration, environment, covered) },
            abandon = { covered -> covered.run.handler.terminateAbandoned() },
        )
    }

    internal class Covered(
        val run: TestoRunConfiguration.PreparedRun,
        val flags: List<Pair<CoverageFormat, String>>,
        /**
         * A warning printed above the run's output: the module probe could not tell whether the driver's extension is
         * loaded, or turbocov is loaded beside an extension it cannot collect with.
         */
        val unverifiedExtension: String?,
    )

    protected open fun configurationForRun(configuration: TestoRunConfiguration): TestoRunConfiguration = configuration

    protected open fun started(env: ExecutionEnvironment, properties: TestoConsoleProperties) = Unit

    private fun show(configuration: TestoRunConfiguration, environment: ExecutionEnvironment, covered: Covered): RunContentDescriptor? {
        val project = configuration.project
        val result = TestoRunState(configuration, environment).show(covered.run)
        val console = result.executionConsole as SMTRunnerConsoleView
        val properties = console.properties as TestoConsoleProperties
        started(environment, properties)
        val flagFiles = flagLocalDataFiles(covered.flags)
        // The flags' own reports win the one-per-format choice over a report some testo.php writer put elsewhere.
        properties.coverageFlagPaths = flagFiles
        covered.unverifiedExtension?.let {
            console.print("$it\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        }
        result.processHandler.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) {
                ApplicationManager.getApplication().executeOnPooledThread {
                    properties.copyReportsToLocal()
                    autoApplyCoverage(project, properties, flagFiles)
                }
            }
        })
        return RunContentBuilder(result, environment).showRunContent(environment.contentToReuse)
    }

    companion object {
        /**
         * The coverage run of [configuration]: the driver switched on, the report flags pointed at [localCoverage]'s
         * siblings as the environment sees them. Refuses before start what cannot collect anything: PHPDBG, and a driver
         * whose extension the environment is known to lack. Off the EDT: the module probe runs a process.
         */
        internal fun prepare(
            configuration: TestoRunConfiguration,
            localCoverage: String?,
            processHandler: (GeneralCommandLine) -> ProcessHandler = TestoRunConfiguration::defaultProcessHandler,
        ): Covered {
            val selection = configuration.selection
            val driver = selection.coverageDriver
            if (driver == TestoCoverageDriver.PHPDBG) {
                throw ExecutionException("Cannot collect coverage with PHPDBG on OpenIDE: runs start php itself. Choose Xdebug, PCOV or turbocov.")
            }
            val flags = TestoCoverageArguments.flagLocalPaths(selection, localCoverage)
            var unverified: String? = null
            val addition = { launch: TestoLaunch ->
                unverified = checkExtension(driver, launch)
                val reports = flags.map { (_, local) -> launch.coverageReport(Path.of(local)) }
                TestoRunConfiguration.RunAddition(
                    TestoCoverageArguments.reportArguments(flags, reports.map { it.path }) +
                        TestoCoverageArguments.extraArguments(selection),
                    reports,
                    if (driver != TestoCoverageDriver.TURBOCOV) emptyList()
                    else TestoTurbocov.iniOptions(selection, turbocovCollectPaths(selection, launch)).map { (name, value) -> "-d$name=$value" },
                )
            }
            val run = configuration.prepare(
                phpArguments = phpArguments(driver),
                environmentVariables = variables(driver),
                addition = addition,
                processHandler = processHandler,
            )
            return Covered(run, flags, unverified)
        }

        /**
         * The `turbocov.collect_paths` of a turbocov run ([TestoTurbocov.collectPaths]). Without one in the
         * configuration, null when the interpreter sets it itself: in the configuration's interpreter options, or in
         * its php.ini as [iniProbe] reads it.
         */
        private fun turbocovCollectPaths(selection: TestoRunSelection, launch: TestoLaunch): String? {
            selection.turbocovCollectPaths.trim().takeIf { it.isNotEmpty() }?.let { return it }
            if (TestoTurbocov.setsOption(launch.interpreterOptions, TestoTurbocov.COLLECT_PATHS)) return null
            if (iniProbe(launch) != null) return null

            val workingDirectory = launch.workingDirectory
            val configFile = launch.localConfigurationFile() ?: "$workingDirectory/testo.php"
            val sources = runCatching { File(configFile).readText() }.getOrNull()
                ?.let { TestoTurbocov.sourcePaths(it, PathUtil.getParentPath(configFile), workingDirectory) }
                .orEmpty()
            return TestoTurbocov.collectPaths("", sources, workingDirectory, launch.environment::toEnvironment)
        }

        /**
         * The interpreter's own `turbocov.collect_paths`, read off `php -i` where the run starts; null when it sets none,
         * or when PHP could not tell: the run then passes the derived value, which collects at worst more than asked.
         * PHP for OpenIDE reads no php.ini settings for a plugin, so this starts php once more. Replaced in tests.
         */
        internal var iniProbe: (TestoLaunch) -> String? = { launch ->
            try {
                val command = launch.environment.command(
                    ParametersList.parse(launch.interpreterOptions).toList() + "-i",
                    File(launch.workingDirectory),
                )
                val output = CapturingProcessHandler(command).runProcess(INI_PROBE_TIMEOUT_MS)
                output.stdout.takeIf { output.exitCode == 0 && !output.isTimeout }
                    ?.let { TestoTurbocov.iniValue(it, TestoTurbocov.COLLECT_PATHS) }
            } catch (_: ExecutionException) {
                null
            }
        }

        private const val INI_PROBE_TIMEOUT_MS = 20_000

        private fun phpArguments(driver: TestoCoverageDriver): List<String> =
            if (driver == TestoCoverageDriver.PCOV) listOf("-dpcov.enabled=1") else emptyList()

        private fun variables(driver: TestoCoverageDriver): Map<String, String> =
            if (driver == TestoCoverageDriver.XDEBUG) mapOf("XDEBUG_MODE" to "coverage") else emptyMap()

        /**
         * Whether the driver's extension is loaded where the process runs: refuses when the probe lists the modules
         * without it, or when PHP did not start for the probe — the run would not start either. Any other failed
         * probe says nothing either way and answers a warning naming why.
         */
        private fun checkExtension(driver: TestoCoverageDriver, launch: TestoLaunch): String? {
            val (extension, name) = when (driver) {
                TestoCoverageDriver.PCOV -> "pcov" to "PCOV"
                TestoCoverageDriver.TURBOCOV -> "turbocov" to "turbocov"
                else -> "xdebug" to "Xdebug"
            }
            val environment = launch.environment.displayName
            val failure = when (val probe = launch.environment.probeModules(File(launch.workingDirectory))) {
                is PhpModuleProbeResult.Known -> {
                    if (driver == TestoCoverageDriver.TURBOCOV) {
                        return when (val check = TestoCoverageExtensions.checkTurbocov(probe.modules, environment)) {
                            is TestoCoverageExtensionCheck.Refused -> throw ExecutionException(check.message)
                            is TestoCoverageExtensionCheck.Warned -> check.message
                            TestoCoverageExtensionCheck.Ready -> null
                        }
                    }
                    if (extension in probe.modules) return null
                    throw ExecutionException(
                        "Cannot collect coverage: $name is not loaded in the PHP of $environment. " +
                            "Enable the $extension extension there, or choose the other engine in the configuration.",
                    )
                }
                is PhpModuleProbeResult.Unknown -> probe.failure
            }
            if (failure.kind == PhpModuleProbeFailureKind.START_FAILURE) {
                throw ExecutionException(sentences("Cannot collect coverage: the PHP of $environment did not start.", failure.message))
            }
            return sentences(
                "Testo: could not check whether $name is loaded in $environment.",
                failure.message,
                "Without it the run writes no coverage.",
            )
        }

        private fun sentences(vararg parts: String): String = parts.filter { it.isNotBlank() }.joinToString(" ")
    }
}
