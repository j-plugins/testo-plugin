package com.github.xepozz.testo.phpstorm.baseline

import com.github.xepozz.testo.launch.TestoCoverageDriver
import com.github.xepozz.testo.launch.TestoSavedConfiguration
import com.github.xepozz.testo.phpstorm.coverage.TestoMutationProgramRunner
import com.github.xepozz.testo.phpstorm.coverageDriver
import com.github.xepozz.testo.phpstorm.setCoverageDriver
import com.github.xepozz.testo.phpstorm.tests.run.TestoRunConfiguration
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jetbrains.php.phpunit.coverage.PhpUnitCoverageEngine.CoverageEngine
import com.jetbrains.php.testFramework.run.PhpTestRunnerSettings.Scope
import org.jdom.Element

/**
 * The XML a Testo run configuration is saved as — every runner field set, the IDE's own settings set — and how a
 * configuration saved in the pre-list shape (`group`, `exclude_group`, `suite` attributes) is read and written back.
 */
class PersistenceBaselineTest : BasePlatformTestCase() {

    private fun write(configuration: TestoRunConfiguration): String {
        val element = Element("configuration")
        configuration.writeExternal(element)
        return JDOMUtil.write(element)
    }

    private fun full(): TestoRunConfiguration = BaselineSettings.newConfiguration(project, "Full").also { configuration ->
        configuration.settings.commandLineSettings.apply {
            workingDirectory = "/work/app"
            envs.putAll(linkedMapOf("APP_ENV" to "test", "XDEBUG_MODE" to "off"))
            isPassParentEnvs = false
            setParameters("-d memory_limit=1G")
            interpreterSettings.interpreterName = "PHP 8.4 (Docker)"
        }
        configuration.testoSettings.getTestoRunnerSettings().apply {
            scope = Scope.Method
            selectedType = "Unit"
            directoryPath = "/work/app/tests"
            filePath = "/work/app/tests/CalcTest.php"
            methodName = "\\App\\CalcTest::med:3:0"
            isUseAlternativeConfigurationFile = true
            configurationFilePath = "/work/app/testo.php"
            testRunnerOptions = "-q --stop-on-failure"
            command = "list"
            testoTypes = mutableListOf("bench")
            suites = mutableListOf("Unit", "My, Suite")
            groups = mutableListOf("db", "a,b")
            excludeGroups = mutableListOf("slow")
            dataProviderIndex = 3
            dataSetIndex = 0
            coverageEngine = CoverageEngine.PCOV
            coverageClover = true
            coverageCobertura = false
            coverageXml = false
            coverageLevel = "path"
            coverageOptions = "--type=test"
            parallel = 4
            parallelTestingEnabled = true
            logHtml = false
            logJunit = true
            infectionScope = "git-lines"
            infectionGitDiffBase = "main"
            infectionThreads = "4"
            infectionOnlyCoveringTestCases = true
            infectionWithUncovered = true
            infectionTimeoutsAsEscaped = true
            infectionMutators = "@default"
            infectionStaticAnalysisTool = "phpstan"
            infectionOptions = "--debug"
            binaryPath = "/opt/testo/bin/testo"
            interpreterId = "compose-id"
        }
    }

    fun testSavedXml() {
        val out = StringBuilder()
        out.appendLine("== defaults")
        out.appendLine(write(BaselineSettings.newConfiguration(project, "Defaults")))
        out.appendLine("== every field")
        val full = full()
        out.appendLine(write(full))
        out.appendLine("== every field, read back and written again")
        val restored = BaselineSettings.newConfiguration(project, "Restored")
        restored.readExternal(JDOMUtil.load(write(full)))
        out.appendLine(write(restored))
        val settings = restored.testoSettings.getTestoRunnerSettings()
        out.appendLine(Baselines.dump(settings))
        out.appendLine(
            "  infection=[${settings.infectionScope}|${settings.infectionGitDiffBase}|${settings.infectionThreads}|" +
                "${settings.infectionOnlyCoveringTestCases}|${settings.infectionWithUncovered}|" +
                "${settings.infectionTimeoutsAsEscaped}|${settings.infectionMutators}|" +
                "${settings.infectionStaticAnalysisTool}|${settings.infectionOptions}]"
        )
        out.appendLine("  binaryPath=${settings.binaryPath}")
        out.appendLine("  interpreterId=${settings.interpreterId}")
        Baselines.assertMatches("persistence", out.toString())
    }

    private fun find(element: Element, name: String): Element? =
        if (element.name == name) element else element.children.firstNotNullOfOrNull { find(it, name) }

    fun testLegacyShape() {
        val saved = JDOMUtil.load(write(full()))
        val runner = checkNotNull(find(saved, "TestoRunnerSettings")) { "No TestoRunnerSettings in the saved XML" }
        runner.children.filter { it.name in setOf("groups", "exclude_groups", "suites", "testo_types") }.forEach { runner.removeContent(it) }
        runner.setAttribute("group", "db, slow ,,x")
        runner.setAttribute("exclude_group", "flaky")
        runner.setAttribute("suite", "Unit, slow")
        runner.setAttribute("testo_type", "bench")
        val legacy = JDOMUtil.write(saved)

        val restored = BaselineSettings.newConfiguration(project, "Legacy")
        restored.readExternal(JDOMUtil.load(legacy))
        val out = StringBuilder()
        out.appendLine("== legacy input")
        out.appendLine(legacy)
        out.appendLine("== read")
        out.appendLine(Baselines.dump(restored.testoSettings.getTestoRunnerSettings()))
        out.appendLine("== written back")
        out.appendLine(write(restored))
        Baselines.assertMatches("persistence-legacy", out.toString())
    }

    fun testOnlyTestoFieldsChangedAreStillSaved() {
        val configuration = BaselineSettings.newConfiguration(project, "Groups")
        configuration.testoSettings.getTestoRunnerSettings().apply {
            groups = mutableListOf("db")
            coverageXml = false
        }

        val restored = BaselineSettings.newConfiguration(project, "Restored")
        restored.readExternal(JDOMUtil.load(write(configuration)))

        val settings = restored.testoSettings.getTestoRunnerSettings()
        assertEquals(listOf("db"), settings.groups)
        assertFalse(settings.coverageXml)
    }

    // One .run.xml serves both builds: PhpStorm's serializer must write turbocov as the core reads and writes it.
    fun testTurbocovIsSavedAsTheCoreWritesIt() {
        val configuration = BaselineSettings.newConfiguration(project, "Turbocov")
        configuration.testoSettings.getTestoRunnerSettings().apply {
            coverageEngine = CoverageEngine.PCOV
            setCoverageDriver(TestoCoverageDriver.TURBOCOV)
            turbocovCollectPaths = "/app/src:/app/lib"
        }
        val xml = write(configuration)

        val core = TestoSavedConfiguration.readFrom(JDOMUtil.load(xml))
        assertEquals(TestoCoverageDriver.TURBOCOV, core.selection.coverageDriver)
        assertEquals(xml, JDOMUtil.write(Element("configuration").also(core::writeTo)))

        val restored = BaselineSettings.newConfiguration(project, "Restored")
        restored.readExternal(JDOMUtil.load(xml))
        val settings = restored.testoSettings.getTestoRunnerSettings()
        assertEquals(TestoCoverageDriver.TURBOCOV, settings.coverageDriver())
        assertEquals(CoverageEngine.PCOV, settings.coverageEngine)
        assertEquals("/app/src:/app/lib", settings.turbocovCollectPaths)
        assertEquals("/app/src:/app/lib", core.selection.turbocovCollectPaths)
    }

    // A run, a Rerun Failed Tests run and a mutation run all start from clone(), not from the configuration itself.
    fun testCloneKeepsEverySavedFieldApart() {
        val original = full()
        val clone = original.clone() as TestoRunConfiguration
        assertEquals(write(original), write(clone))

        clone.testoSettings.getTestoRunnerSettings().apply {
            groups.add("added")
            suites = mutableListOf("Other")
            filePath = "/work/app/tests/OtherTest.php"
        }
        clone.settings.commandLineSettings.envs["APP_ENV"] = "prod"

        val settings = original.testoSettings.getTestoRunnerSettings()
        assertEquals(listOf("db", "a,b"), settings.groups)
        assertEquals(listOf("Unit", "My, Suite"), settings.suites)
        assertEquals("/work/app/tests/CalcTest.php", settings.filePath)
        assertEquals("test", original.settings.commandLineSettings.envs["APP_ENV"])
    }

    fun testCloneDropsRerunFilters() {
        val original = full()
        original.testoSettings.getTestoRunnerSettings().rerunFilters = listOf("\\App\\CalcTest::adds")

        val clone = original.clone() as TestoRunConfiguration

        // clone() goes through writeExternal, which skips the transient filters: whoever clones a rerun carries them.
        assertEquals(emptyList<String>(), clone.testoSettings.getTestoRunnerSettings().rerunFilters)
        assertFalse(write(original).contains("CalcTest::adds"))
    }

    fun testMutationRunKeepsRerunFiltersAndForcesItsReports() {
        val original = full()
        original.testoSettings.getTestoRunnerSettings().apply {
            rerunFilters = listOf("\\App\\CalcTest::adds", "\\App\\medianOf")
            coverageXml = false
            logJunit = false
        }

        val prepared = TestoMutationProgramRunner().prepare(original).testoSettings.getTestoRunnerSettings()

        assertEquals(listOf("\\App\\CalcTest::adds", "\\App\\medianOf"), prepared.rerunFilters)
        assertTrue(prepared.coverageXml)
        assertTrue(prepared.logJunit)
        val settings = original.testoSettings.getTestoRunnerSettings()
        assertFalse(settings.coverageXml)
        assertFalse(settings.logJunit)
    }
}
