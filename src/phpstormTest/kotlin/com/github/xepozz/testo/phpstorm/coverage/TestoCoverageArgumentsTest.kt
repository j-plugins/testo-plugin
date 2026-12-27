package com.github.xepozz.testo.phpstorm.coverage

import com.github.xepozz.testo.coverage.flagLocalDataFiles
import com.github.xepozz.testo.coverage.format.CoverageFormat
import com.github.xepozz.testo.launch.TestoCoverageDriver
import com.github.xepozz.testo.launch.TestoCoverageExtensionCheck
import com.github.xepozz.testo.phpstorm.setCoverageDriver
import com.github.xepozz.testo.phpstorm.tests.run.TestoRunnerSettings
import com.jetbrains.php.phpunit.coverage.PhpUnitCoverageEngine.CoverageEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path

/**
 * Pure-logic tests for the Coverage run's CLI-flag mapping: which formats the settings enable, the local path each one
 * writes to, and the flag spelling. The methods are on the runner, so the test extends it (no platform state needed).
 * Also pins the public runner/executor id constants referenced by plugin.xml.
 */
class TestoCoverageArgumentsTest : TestoCoverageProgramRunner() {

    private val base = "/tmp/report@cfg.xml"

    @Test
    fun defaultsRequestCoberturaAndCoverageXmlButNotClover() {
        val flags = coverageFlagLocalPaths(TestoRunnerSettings(), base)
        assertEquals(
            listOf(
                CoverageFormat.COBERTURA to "/tmp/report@cfg-cobertura.xml",
                CoverageFormat.COVERAGE_XML to "/tmp/report@cfg-coverage-xml",
            ),
            flags,
        )
    }

    @Test
    fun everyFormatEnabledYieldsThreeFlags() {
        val settings = TestoRunnerSettings(coverageClover = true)
        val flags = coverageFlagLocalPaths(settings, base)
        assertEquals(
            listOf("--coverage-clover=/tmp/report@cfg-clover.xml"),
            flags.filter { it.first == CoverageFormat.CLOVER }.map { coverageFlagFor(it.first, it.second) },
        )
        assertEquals(3, flags.size)
    }

    @Test
    fun noBasePathMeansNoFlags() {
        assertTrue(coverageFlagLocalPaths(TestoRunnerSettings(), null).isEmpty())
        assertTrue(coverageFlagLocalPaths(TestoRunnerSettings(), "").isEmpty())
    }

    @Test
    fun everyFormatDisabledMeansNoFlags() {
        val settings = TestoRunnerSettings(coverageCobertura = false, coverageXml = false)
        assertTrue(coverageFlagLocalPaths(settings, base).isEmpty())
    }

    @Test
    fun pathWithSpacesIsKeptVerbatimInSingleFlag() {
        assertEquals(
            "--coverage-cobertura=/path with space/r-cobertura.xml",
            coverageFlagFor(CoverageFormat.COBERTURA, "/path with space/r-cobertura.xml"),
        )
    }

    @Test
    fun flagDataFilesPointAtIndexXmlForCoverageXml() {
        val files = flagLocalDataFiles(
            listOf(
                CoverageFormat.COBERTURA to "/tmp/r-cobertura.xml",
                CoverageFormat.COVERAGE_XML to "/tmp/r-coverage-xml",
            )
        )
        assertEquals(Path.of("/tmp/r-cobertura.xml"), files[0])
        assertEquals(Path.of("/tmp/r-coverage-xml/index.xml"), files[1])
    }

    @Test
    fun coverageOnlyOptionsDefaultToExcludingBenchmarks() {
        // The default engine/report (Xdebug + Cobertura) turns auto into branch, so the level leads the options.
        assertEquals(listOf("--coverage-level=branch", "--type=!bench"), extraCoverageArguments(TestoRunnerSettings()))
    }

    @Test
    fun coverageOnlyOptionsAreSplitLikeACommandLine() {
        val settings = TestoRunnerSettings(coverageOptions = """--type=!bench --filter "a b"""", coverageCobertura = false)

        assertEquals(listOf("--type=!bench", "--filter", "a b"), extraCoverageArguments(settings))
    }

    @Test
    fun emptyCoverageOnlyOptionsAddNothing() {
        val settings = TestoRunnerSettings(coverageOptions = "   ", coverageLevel = "auto", coverageCobertura = false)
        assertTrue(extraCoverageArguments(settings).isEmpty())
    }

    @Test
    fun autoWithXdebugAndCoberturaCollectsBranches() {
        assertEquals("branch", resolveCoverageLevel(TestoRunnerSettings()))
    }

    @Test
    fun autoWithXdebugAndCloverCollectsBranches() {
        assertEquals("branch", resolveCoverageLevel(TestoRunnerSettings(coverageCobertura = false, coverageClover = true)))
    }

    @Test
    fun autoWithoutCoberturaSendsNoLevelFlag() {
        val settings = TestoRunnerSettings(coverageCobertura = false)
        assertEquals(null, resolveCoverageLevel(settings))
        assertTrue(extraCoverageArguments(settings).none { it.startsWith("--coverage-level") })
    }

    @Test
    fun autoWithPcovSendsNoLevelFlag() {
        val settings = TestoRunnerSettings(coverageEngine = CoverageEngine.PCOV)
        assertEquals(null, resolveCoverageLevel(settings))
    }

    @Test
    fun chosenLevelWinsOverTheAutoBranchDefault() {
        val settings = TestoRunnerSettings(coverageLevel = "line")

        assertEquals(listOf("--coverage-level=line", "--type=!bench"), extraCoverageArguments(settings))
    }

    @Test
    fun turbocovIsCheckedAgainstTheStoredExtensions() {
        assertEquals(TestoCoverageExtensionCheck.Ready, checkTurbocov("PHP 8.4", setOf("Core", "turbocov")))
        assertTrue(checkTurbocov("PHP 8.4", setOf("Core")) is TestoCoverageExtensionCheck.Refused)
        assertTrue(checkTurbocov("PHP 8.4", setOf("turbocov", "pcov")) is TestoCoverageExtensionCheck.Warned)
    }

    @Test
    fun turbocovWithoutAStoredPhpinfoRunsWithAWarning() {
        val check = checkTurbocov("PHP 8.4", null)

        check as TestoCoverageExtensionCheck.Warned
        assertTrue(check.message, check.message.contains("could not check whether turbocov is loaded in PHP 8.4"))
    }

    @Test
    fun turbocovCollectsBranchesOnAutoLikeXdebug() {
        val settings = TestoRunnerSettings(coverageClover = true).apply { setCoverageDriver(TestoCoverageDriver.TURBOCOV) }
        assertEquals(listOf("--coverage-level=branch", "--type=!bench"), extraCoverageArguments(settings))
    }

    @Test
    fun executorIdIsCoverage() {
        assertEquals("Coverage", EXECUTOR_ID)
    }

    @Test
    fun runnerIdIsStable() {
        assertEquals("TestoCoverageRunner", RUNNER_ID)
        assertEquals(RUNNER_ID, runnerId)
    }
}
