package com.github.xepozz.testo.openide

import com.github.xepozz.testo.launch.TestoCoverageArguments
import com.github.xepozz.testo.launch.TestoCoverageDriver
import com.github.xepozz.testo.launch.TestoScope
import com.github.xepozz.testo.openide.coverage.TestoCoverageProgramRunner
import com.github.xepozz.testo.openide.tests.run.TestoLaunch
import com.github.xepozz.testo.openide.tests.run.TestoRunConfiguration
import com.github.xepozz.testo.openide.tests.run.TestoRunConfigurationType
import com.intellij.execution.ExecutionException
import com.intellij.execution.process.NopProcessHandler
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import ru.openide.openphp.settings.launch.PhpExposedPath
import ru.openide.openphp.settings.launch.PhpLaunchEnvironment
import ru.openide.openphp.settings.launch.PhpLaunchLocality
import ru.openide.openphp.settings.launch.PhpModuleProbeFailure
import ru.openide.openphp.settings.launch.PhpModuleProbeFailureKind
import ru.openide.openphp.settings.launch.PhpModuleProbeResult
import java.io.File
import java.nio.file.Path

/** A Coverage run: the driver switched on, the reports where the IDE reads them, and what refuses it before start. */
class TestoCoverageRunnerTest : BasePlatformTestCase() {
    private lateinit var defaultEnvironment: (com.intellij.openapi.project.Project) -> PhpLaunchEnvironment
    private lateinit var defaultIniProbe: (TestoLaunch) -> String?
    /** What the interpreter's php.ini sets `turbocov.collect_paths` to, as the probe reads it. */
    private var iniCollectPaths: String? = null
    private lateinit var app: File
    private lateinit var coverage: File

    override fun setUp() {
        super.setUp()
        defaultEnvironment = TestoRunConfiguration.environmentProvider
        defaultIniProbe = TestoCoverageProgramRunner.iniProbe
        TestoCoverageProgramRunner.iniProbe = { iniCollectPaths }
        app = FileUtil.createTempDirectory("testo-coverage-app", null)
        File(app, "vendor/bin/testo").apply { parentFile.mkdirs(); writeText("#!/usr/bin/env php\n") }
        coverage = FileUtil.createTempDirectory("testo-coverage", null)
    }

    override fun tearDown() {
        try {
            TestoRunConfiguration.environmentProvider = defaultEnvironment
            TestoCoverageProgramRunner.iniProbe = defaultIniProbe
        } finally {
            super.tearDown()
        }
    }

    private val wd get() = FileUtil.toSystemIndependentName(app.path)
    private val localCoverage get() = FileUtil.toSystemIndependentName(coverage.path) + "/Covered@testo.xml"

    private fun covered(
        driver: TestoCoverageDriver,
        environment: PhpLaunchEnvironment = FakeLaunchEnvironment(modules = setOf("core", "xdebug", "pcov")),
        setup: TestoRunConfiguration.() -> Unit = {},
    ): TestoCoverageProgramRunner.Covered {
        TestoRunConfiguration.environmentProvider = { environment }
        val configuration = TestoRunConfigurationType.instance().createTemplateConfiguration(project).apply {
            name = "Covered"
            options.binaryPath = "$wd/vendor/bin/testo"
            options.workingDirectory = wd
            selection = selection.apply {
                scope = TestoScope.FILE
                filePath = "$wd/tests/CalcTest.php"
                coverageDriver = driver
                logHtml = false
            }
            setup()
        }
        return TestoCoverageProgramRunner.prepare(configuration, localCoverage) { NopProcessHandler() }
    }

    fun testXdebugIsSwitchedToCoverageMode() {
        val command = covered(TestoCoverageDriver.XDEBUG).run.command

        assertEquals("coverage", command.environment["XDEBUG_MODE"])
        assertFalse(command.parametersList.list.contains("-dpcov.enabled=1"))
    }

    fun testPcovIsEnabledAheadOfTheBinary() {
        val command = covered(TestoCoverageDriver.PCOV).run.command

        assertEquals("-dpcov.enabled=1", command.parametersList.list.first())
        assertNull(command.environment["XDEBUG_MODE"])
    }

    fun testTurbocovRunsWithNeitherPcovNorXdebugSwitchedOn() {
        val covered = covered(TestoCoverageDriver.TURBOCOV, FakeLaunchEnvironment(modules = setOf("core", "turbocov")))
        val command = covered.run.command

        assertNull(command.environment["XDEBUG_MODE"])
        assertFalse(command.parametersList.list.any { it.startsWith("-dpcov.") })
        assertNull(covered.unverifiedExtension)
    }

    fun testTurbocovMissingRefusesTheRun() {
        val refusal = thrown<ExecutionException> {
            covered(TestoCoverageDriver.TURBOCOV, FakeLaunchEnvironment(modules = setOf("core", "pcov")))
        }
        assertTrue(refusal.message, refusal.message!!.contains("turbocov is not loaded in the PHP of fake"))
    }

    fun testXdebugBesideTurbocovRunsWithAWarning() {
        val warning = covered(TestoCoverageDriver.TURBOCOV, FakeLaunchEnvironment(modules = setOf("turbocov", "xdebug")))
            .unverifiedExtension!!
        assertTrue(warning, warning.contains("Xdebug loaded next to turbocov"))
    }

    private val turbocov get() = FakeLaunchEnvironment(modules = setOf("core", "turbocov"))

    private fun turbocovSettings(
        environment: PhpLaunchEnvironment = turbocov,
        setup: TestoRunConfiguration.() -> Unit = {},
    ): List<String> = covered(TestoCoverageDriver.TURBOCOV, environment, setup).run.command.parametersList.list
        .filter { it.startsWith("-dturbocov.") }

    fun testTurbocovCollectsTheSrcOfTestoPhpAndBranchesForCobertura() {
        File(app, "testo.php").writeText("<?php return new ApplicationConfig(src: [__DIR__ . '/src', 'lib']);")

        assertEquals(
            listOf("-dturbocov.branches=1", "-dturbocov.collect_paths=$wd/src:$wd/lib"),
            turbocovSettings(),
        )
    }

    fun testTurbocovCollectPathsAreAsTheEnvironmentSeesThem() {
        File(app, "testo.php").writeText("<?php return new ApplicationConfig(src: ['src']);")
        val docker = FakeLaunchEnvironment(modules = setOf("turbocov"), mappings = mapOf(wd to "/app"))

        assertTrue(turbocovSettings(docker).contains("-dturbocov.collect_paths=/app/src"))
    }

    fun testWithoutSrcTurbocovCollectsTheWorkingDirectory() {
        assertTrue(turbocovSettings().contains("-dturbocov.collect_paths=$wd"))
    }

    fun testTheFieldIsPassedAsWrittenEvenWhenTheInterpreterSetsTheSetting() {
        iniCollectPaths = "/etc/src"

        val settings = turbocovSettings {
            selection = selection.apply { turbocovCollectPaths = "/app/a:/app/b"; coverageLevel = "line" }
        }
        assertEquals(listOf("-dturbocov.collect_paths=/app/a:/app/b"), settings)
    }

    fun testCollectPathsAreLeftToTheInterpreterWhoseIniSetsThem() {
        iniCollectPaths = "/etc/src"

        assertEquals(listOf("-dturbocov.branches=1"), turbocovSettings())
    }

    fun testCollectPathsAreLeftToInterpreterOptionsThatSetThem() {
        val settings = turbocovSettings { options.interpreterOptions = "-d turbocov.collect_paths=/opt/src" }

        assertFalse(settings.any { it.startsWith("-dturbocov.collect_paths") })
    }

    fun testOnlyTurbocovGetsTurbocovSettings() {
        val command = covered(TestoCoverageDriver.PCOV).run.command

        assertFalse(command.parametersList.list.any { it.startsWith("-dturbocov.") })
    }

    fun testTheReportFlagsAreTheCoreOnes() {
        val covered = covered(TestoCoverageDriver.XDEBUG)
        val configuration = TestoRunConfigurationType.instance().createTemplateConfiguration(project)
        val selection = configuration.selection.apply { coverageDriver = TestoCoverageDriver.XDEBUG }
        val expected = TestoCoverageArguments.reportArguments(covered.flags, covered.flags.map { Path.of(it.second).toString() }) +
            TestoCoverageArguments.extraArguments(selection)

        val arguments = covered.run.command.parametersList.list
        val start = arguments.indexOf(expected.first())
        assertTrue("Missing ${expected.first()} in $arguments", start >= 0)
        assertEquals(expected, arguments.subList(start, start + expected.size))
    }

    fun testAnExtensionKnownToBeMissingRefusesTheRun() {
        val refusal = thrown<ExecutionException> {
            covered(TestoCoverageDriver.XDEBUG, FakeLaunchEnvironment(modules = setOf("core", "pcov")))
        }
        assertTrue(refusal.message, refusal.message!!.contains("Xdebug is not loaded"))
    }

    fun testAProbeThatTimedOutRunsWithItsReason() {
        val probe = failedProbe(PhpModuleProbeFailureKind.TIMEOUT, "The PHP module check timed out after 5000 ms.", timeoutMillis = 5000)

        assertEquals(
            "Testo: could not check whether PCOV is loaded in fake. The PHP module check timed out after 5000 ms. " +
                "Without it the run writes no coverage.",
            covered(TestoCoverageDriver.PCOV, probe).unverifiedExtension,
        )
    }

    fun testEveryInconclusiveProbeRunsWithItsReason() {
        val failures = mapOf(
            PhpModuleProbeFailureKind.NON_ZERO_EXIT to "The PHP module check exited with code 255.",
            PhpModuleProbeFailureKind.INVALID_RESPONSE to "The PHP module check returned an empty or invalid module list.",
            PhpModuleProbeFailureKind.NO_INFORMATION to "The interpreter did not return module information.",
        )
        for ((kind, message) in failures) {
            val warning = covered(TestoCoverageDriver.XDEBUG, failedProbe(kind, message)).unverifiedExtension!!
            assertTrue(warning, warning.contains(" $message Without it"))
        }
    }

    fun testAPhpThatDidNotStartForTheProbeRefusesTheRun() {
        val message = "The PHP module check could not start: Cannot run program \"php\": CreateProcess error=2."
        val refusal = thrown<ExecutionException> {
            covered(TestoCoverageDriver.XDEBUG, failedProbe(PhpModuleProbeFailureKind.START_FAILURE, message))
        }
        assertEquals("Cannot collect coverage: the PHP of fake did not start. $message", refusal.message)
    }

    private fun failedProbe(kind: PhpModuleProbeFailureKind, message: String, exitCode: Int? = null, timeoutMillis: Int? = null) =
        FakeLaunchEnvironment(probe = PhpModuleProbeResult.Unknown(PhpModuleProbeFailure(kind, message, exitCode, timeoutMillis)))

    fun testPhpdbgIsRefusedBeforeStart() {
        val refusal = thrown<ExecutionException> { covered(TestoCoverageDriver.PHPDBG) }
        assertTrue(refusal.message, refusal.message!!.contains("PHPDBG"))
    }

    fun testAReportDirectoryOutOfReachRefusesTheRun() {
        val unreachable = FakeLaunchEnvironment(
            locality = PhpLaunchLocality.Container("host.docker.internal"),
            modules = setOf("xdebug"),
            exposed = { PhpExposedPath.Unreachable("no volume holds $it") },
        )

        val refusal = thrown<ExecutionException> { covered(TestoCoverageDriver.XDEBUG, unreachable) }
        assertTrue(refusal.message, refusal.message!!.contains("no volume holds"))
        assertTrue("The coverage report refuses, not the skipped JUnit one: ${refusal.message}", refusal.message!!.contains("Covered@testo-"))
    }
}
