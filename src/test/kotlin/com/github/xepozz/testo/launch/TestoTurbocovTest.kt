package com.github.xepozz.testo.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TestoTurbocovTest {

    private fun sources(php: String) = TestoTurbocov.sourcePaths(php, "/work/app/config", "/work/app")

    @Test
    fun aRelativeSrcIsResolvedAgainstTheWorkingDirectory() {
        assertEquals(listOf("/work/app/src", "/work/app/lib"), sources("<?php return new ApplicationConfig(src: ['src', './lib']);"))
    }

    @Test
    fun dirIsTheDirectoryOfTestoPhp() {
        assertEquals(
            listOf("/work/app/src"),
            sources("<?php return new \\Testo\\Application\\Config\\ApplicationConfig(src: [__DIR__ . '/../src']);"),
        )
    }

    @Test
    fun srcIsTheFirstPositionalArgumentWhenNotNamed() {
        assertEquals(listOf("/work/app/src"), sources("<?php return new ApplicationConfig(['src'], suites: [new SuiteConfig('x')]);"))
    }

    @Test
    fun aFinderConfigGivesItsIncludesNotItsExcludes() {
        val php = """
            <?php
            use Testo\Application\Config\{ApplicationConfig, FinderConfig};
            return new ApplicationConfig(
                // the code under test
                src: new FinderConfig(
                    include: [__DIR__ . '/src', "plugin"],
                    exclude: ['src/Generated'],
                ),
            );
        """.trimIndent()
        assertEquals(listOf("/work/app/config/src", "/work/app/plugin"), sources(php))
    }

    @Test
    fun entriesOfOtherShapesAreLeftOut() {
        assertEquals(
            listOf("/work/app/src"),
            sources("<?php return new ApplicationConfig(src: [\$root . '/x', dirname(__DIR__), \"\$dir/y\", 'src']);"),
        )
    }

    @Test
    fun noApplicationConfigOrNoSrcGivesNoPaths() {
        assertEquals(emptyList<String>(), sources("<?php return [];"))
        assertEquals(emptyList<String>(), sources("<?php return new ApplicationConfig(suites: []);"))
        assertEquals(emptyList<String>(), sources("<?php /* new ApplicationConfig(src: ['src']) */ return 1;"))
    }

    @Test
    fun theFieldWinsAsWritten() {
        assertEquals("@changed.txt", TestoTurbocov.collectPaths(" @changed.txt ", listOf("/work/app/src"), "/work/app") { "/app" })
    }

    @Test
    fun sourcesAreMappedAndJoinedWithColons() {
        val paths = TestoTurbocov.collectPaths("", listOf("/work/app/src", "/work/app/lib"), "/work/app") { it.replace("/work/app", "/app") }
        assertEquals("/app/src:/app/lib", paths)
    }

    @Test
    fun withoutSourcesTheWorkingDirectoryIsCollected() {
        assertEquals("/app", TestoTurbocov.collectPaths("", emptyList(), "/work/app") { it.replace("/work/app", "/app") })
    }

    @Test
    fun anOptionSetByTheInterpreterIsFoundInEitherSpelling() {
        assertTrue(TestoTurbocov.setsOption("-d memory_limit=1G -d turbocov.collect_paths=/app", TestoTurbocov.COLLECT_PATHS))
        assertTrue(TestoTurbocov.setsOption("-dturbocov.collect_paths=@list.txt", TestoTurbocov.COLLECT_PATHS))
        assertFalse(TestoTurbocov.setsOption("-d turbocov.branches=1", TestoTurbocov.COLLECT_PATHS))
        assertFalse(TestoTurbocov.setsOption(null, TestoTurbocov.COLLECT_PATHS))
    }

    @Test
    fun branchesAreSwitchedOnForBranchAndPathOnly() {
        fun options(level: String, cobertura: Boolean = true) = TestoTurbocov.iniOptions(
            TestoRunSelection(coverageDriver = TestoCoverageDriver.TURBOCOV, coverageLevel = level, coverageCobertura = cobertura),
            null,
        )
        assertEquals(listOf(TestoTurbocov.BRANCHES to "1"), options("auto"))
        assertEquals(emptyList<Pair<String, String>>(), options("auto", cobertura = false))
        assertEquals(listOf(TestoTurbocov.BRANCHES to "1"), options("branch"))
        assertEquals(listOf(TestoTurbocov.BRANCHES to "1"), options("path"))
        assertEquals(emptyList<Pair<String, String>>(), options("line"))
    }

    @Test
    fun collectPathsAreAddedWhenGiven() {
        val options = TestoTurbocov.iniOptions(TestoRunSelection(coverageDriver = TestoCoverageDriver.TURBOCOV, coverageLevel = "line"), "/app/src")
        assertEquals(listOf(TestoTurbocov.COLLECT_PATHS to "/app/src"), options)
    }

    @Test
    fun theIniValueIsTheLocalColumnOfPhpInfo() {
        val phpInfo = """
            turbocov

            turbocov.branches => 0 => 0
            turbocov.collect_paths => /app/src:/app/lib => /etc/src
        """.trimIndent()
        assertEquals("/app/src:/app/lib", TestoTurbocov.iniValue(phpInfo, TestoTurbocov.COLLECT_PATHS))
    }

    @Test
    fun anUnsetOrAbsentIniValueIsNull() {
        assertEquals(null, TestoTurbocov.iniValue("turbocov.collect_paths => no value => no value", TestoTurbocov.COLLECT_PATHS))
        assertEquals(null, TestoTurbocov.iniValue("pcov.enabled => 1 => 1", TestoTurbocov.COLLECT_PATHS))
    }
}
