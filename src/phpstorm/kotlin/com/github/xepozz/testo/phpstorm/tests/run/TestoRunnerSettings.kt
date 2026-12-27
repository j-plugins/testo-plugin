package com.github.xepozz.testo.phpstorm.tests.run

import com.github.xepozz.testo.launch.TestoRunSelection
import com.github.xepozz.testo.launch.TestoSavedConfiguration
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.Transient
import com.intellij.util.xmlb.annotations.XCollection
import com.jetbrains.php.phpunit.coverage.PhpUnitCoverageEngine.CoverageEngine
import com.jetbrains.php.testFramework.run.PhpTestRunnerSettings

@Tag("TestoRunnerSettings")
class TestoRunnerSettings(
    var dataProviderIndex: Int = -1,
    var dataSetIndex: Int = -1,
    var coverageEngine: CoverageEngine = CoverageEngine.XDEBUG,
    var parallelTestingEnabled: Boolean = false,

    @Attribute("command")
    var command: String = "run",

    /** Workers to run on. 1 sends no flag at all — the CLI has no `--parallel` yet, and the editor keeps it there. */
    @Attribute("parallel")
    var parallel: Int = 1,

    // Which coverage reports a Coverage run requests via CLI flags. Clover is off by default: cobertura carries
    // the same lines and branches. coverage-xml adds the per-test overlay.
    @Attribute("coverage_clover")
    var coverageClover: Boolean = false,

    @Attribute("coverage_cobertura")
    var coverageCobertura: Boolean = true,

    @Attribute("coverage_xml")
    var coverageXml: Boolean = true,

    /**
     * A driver [coverageEngine] cannot name, `turbocov`, which wins over it; empty runs [coverageEngine]. The PHP
     * plugin's enum cannot be extended, and the engine stays beside it for a build that does not read this attribute.
     */
    @Attribute(TestoSavedConfiguration.COVERAGE_DRIVER)
    var coverageDriver: String = "",

    /** Depth of the analysis: `--coverage-level=<line|branch|path>`, or [COVERAGE_LEVEL_AUTO] to leave it to testo.php. */
    @Attribute("coverage_level")
    var coverageLevel: String = COVERAGE_LEVEL_AUTO,

    /**
     * Extra CLI arguments a Coverage run adds and an ordinary run does not. Benchmarks are excluded by default:
     * they run the same code many times over, which says nothing about coverage and costs the whole run's time.
     */
    @Attribute("coverage_options")
    var coverageOptions: String = DEFAULT_COVERAGE_OPTIONS,

    /** See [TestoRunSelection.turbocovCollectPaths]. */
    @Attribute("turbocov_collect_paths")
    var turbocovCollectPaths: String = "",

    // Reports written into an IDE-managed folder on every run (`--log-html` / `--log-junit`) and copied into history.
    // JUnit is on by default: with coverage-xml it is what lets mutation testing skip Infection's own initial test run.
    @Attribute("log_html")
    var logHtml: Boolean = true,

    @Attribute("log_junit")
    var logJunit: Boolean = true,

    // Mutation testing, over this configuration's own reports. Each maps onto one Infection flag; empty leaves it to
    // infection.json5.
    @Attribute("infection_scope")
    var infectionScope: String = INFECTION_SCOPE_COVERED,

    @Attribute("infection_git_diff_base")
    var infectionGitDiffBase: String = "",

    @Attribute("infection_threads")
    var infectionThreads: String = "",

    @Attribute("infection_only_covering_test_cases")
    var infectionOnlyCoveringTestCases: Boolean = false,

    @Attribute("infection_with_uncovered")
    var infectionWithUncovered: Boolean = false,

    @Attribute("infection_timeouts_as_escaped")
    var infectionTimeoutsAsEscaped: Boolean = false,

    @Attribute("infection_mutators")
    var infectionMutators: String = "",

    @Attribute("infection_static_analysis_tool")
    var infectionStaticAnalysisTool: String = "",

    @Attribute("infection_options")
    var infectionOptions: String = "",

    /** Never passed to Testo by this build: kept only so a `.run.xml` shared with another build keeps the binary it runs. */
    @Attribute("binary")
    var binaryPath: String = "",

    /** Never used by this build either: another build's handle on the interpreter its runs take. */
    @Attribute("interpreter_id")
    var interpreterId: String = "",
) : PhpTestRunnerSettings() {
    /** Types to run, one `--type` flag each (Testo ORs them); a `!` prefix excludes the type. */
    @get:XCollection(propertyElementName = "testo_types", style = XCollection.Style.v2)
    var testoTypes: MutableList<String> = mutableListOf()

    /** Suite names to run, one `--suite` flag each (Testo ORs them). A name is opaque — spaces and all. */
    @get:XCollection(propertyElementName = "suites", style = XCollection.Style.v2)
    var suites: MutableList<String> = mutableListOf()

    /** Group names to run, one `--group` flag each. A name is opaque: whatever the `#[Group]` attribute spells. */
    @get:XCollection(propertyElementName = "groups", style = XCollection.Style.v2)
    var groups: MutableList<String> = mutableListOf()

    /** Group names to skip, one `--exclude-group` flag each. */
    @get:XCollection(propertyElementName = "exclude_groups", style = XCollection.Style.v2)
    var excludeGroups: MutableList<String> = mutableListOf()

    /**
     * The pre-list persisted form: a single comma-separated string. Only ever read — [migrateLegacyNames] moves it
     * into [groups] and clears it, so saved configurations survive the format change and are rewritten as lists.
     */
    @get:Attribute("group")
    var legacyGroup: String = ""

    /** The pre-list persisted form of [excludeGroups]; see [legacyGroup]. */
    @get:Attribute("exclude_group")
    var legacyExcludeGroup: String = ""

    /** The single-suite persisted form of [suites]. Never split: a suite name may hold anything, commas included. */
    @get:Attribute("suite")
    var legacySuite: String = ""

    /** The single-type persisted form of [testoTypes]; see [legacySuite]. */
    @get:Attribute("testo_type")
    var legacyTestoType: String = ""

    // Set only on a "Rerun Failed Tests" clone, never persisted to the saved configuration.
    @get:Transient
    var rerunFilters: List<String> = emptyList()

    /** Folds any legacy comma-separated names into the list fields. Idempotent: a migrated setting has nothing to do. */
    fun migrateLegacyNames() {
        if (legacyGroup.isNotEmpty()) {
            groups = parseNames(legacyGroup).toMutableList()
            legacyGroup = ""
        }
        if (legacyExcludeGroup.isNotEmpty()) {
            excludeGroups = parseNames(legacyExcludeGroup).toMutableList()
            legacyExcludeGroup = ""
        }
        if (legacySuite.isNotEmpty()) {
            suites = mutableListOf(legacySuite)
            legacySuite = ""
        }
        if (legacyTestoType.isNotEmpty()) {
            testoTypes = mutableListOf(legacyTestoType)
            legacyTestoType = ""
        }
    }

    /** The fields every PHP test framework has; the Testo ones stay as they are. */
    fun copyBaseFrom(settings: PhpTestRunnerSettings) {
        scope = settings.scope
        selectedType = settings.selectedType
        directoryPath = settings.directoryPath
        filePath = settings.filePath
        methodName = settings.methodName
        isUseAlternativeConfigurationFile = settings.isUseAlternativeConfigurationFile
        configurationFilePath = settings.configurationFilePath
        testRunnerOptions = settings.testRunnerOptions
    }

    fun copyInfectionFrom(other: TestoRunnerSettings) {
        infectionScope = other.infectionScope
        infectionGitDiffBase = other.infectionGitDiffBase
        infectionThreads = other.infectionThreads
        infectionOnlyCoveringTestCases = other.infectionOnlyCoveringTestCases
        infectionWithUncovered = other.infectionWithUncovered
        infectionTimeoutsAsEscaped = other.infectionTimeoutsAsEscaped
        infectionMutators = other.infectionMutators
        infectionStaticAnalysisTool = other.infectionStaticAnalysisTool
        infectionOptions = other.infectionOptions
    }

    // The inherited equals compares the PHP plugin's fields alone, so saving, which skips settings equal to the
    // defaults, dropped a configuration that differed from them only in Testo's own fields.
    override fun equals(other: Any?): Boolean =
        super.equals(other) && other is TestoRunnerSettings && persisted() == other.persisted()

    override fun hashCode(): Int = 31 * super.hashCode() + persisted().hashCode()

    private fun persisted(): List<Any?> = listOf(
        dataProviderIndex, dataSetIndex, coverageEngine, parallelTestingEnabled, command, parallel,
        coverageClover, coverageCobertura, coverageXml, coverageDriver, coverageLevel, coverageOptions, turbocovCollectPaths, logHtml, logJunit,
        infectionScope, infectionGitDiffBase, infectionThreads, infectionOnlyCoveringTestCases,
        infectionWithUncovered, infectionTimeoutsAsEscaped, infectionMutators, infectionStaticAnalysisTool,
        infectionOptions, binaryPath, interpreterId, testoTypes, suites, groups, excludeGroups,
        legacyGroup, legacyExcludeGroup, legacySuite, legacyTestoType,
    )

    companion object Companion {
        const val DEFAULT_COVERAGE_OPTIONS = TestoRunSelection.DEFAULT_COVERAGE_OPTIONS

        /** What the run's coverage covers: Infection skips the rest itself, or is given `--filter` with `--with-uncovered`. */
        const val INFECTION_SCOPE_COVERED = "covered"

        /** `--git-diff-lines`: only lines changed against the git base. Infection refuses it together with `--filter`. */
        const val INFECTION_SCOPE_GIT_LINES = "git-lines"

        /** No filter: whatever infection.json5's `source` names and the coverage covers. */
        const val INFECTION_SCOPE_ALL = "all"

        val INFECTION_SCOPES: List<String> = listOf(INFECTION_SCOPE_COVERED, INFECTION_SCOPE_GIT_LINES, INFECTION_SCOPE_ALL)

        /** Offered in the editor and the button's menu; empty is infection.json5's own `threads`. */
        val INFECTION_THREADS: List<String> = listOf("", "max", "1", "2", "4", "8")

        /** The tools `--static-analysis-tool` takes; empty leaves it off. */
        val INFECTION_STATIC_ANALYSIS_TOOLS: List<String> = listOf("", "phpstan")

        /** No `--coverage-level` flag at all: the level configured in testo.php stands. */
        const val COVERAGE_LEVEL_AUTO = TestoRunSelection.COVERAGE_LEVEL_AUTO

        val COVERAGE_LEVELS: List<String> = listOf(COVERAGE_LEVEL_AUTO, "line", "branch", "path")

        /**
         * Reads the comma-separated text of a Group field into names, dropping blanks. The comma lives in the editor
         * (a single text field cannot hold a list otherwise) and in the legacy persisted form — never in the model,
         * so a name coming from `#[Group]` reaches the command line untouched.
         */
        @JvmStatic
        fun parseNames(text: String): List<String> = text
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        /** Renders names back into the editor's text field. */
        @JvmStatic
        fun formatNames(names: List<String>): String = names.joinToString(", ")

        @JvmStatic
        fun fromPhpTestRunnerSettings(settings: PhpTestRunnerSettings): TestoRunnerSettings {
            val runnerSettings = TestoRunnerSettings()
            runnerSettings.copyBaseFrom(settings)

            if (settings is TestoRunnerSettings) {
                runnerSettings.dataProviderIndex = settings.dataProviderIndex
                runnerSettings.dataSetIndex = settings.dataSetIndex
                runnerSettings.coverageEngine = settings.coverageEngine
                runnerSettings.coverageDriver = settings.coverageDriver
                runnerSettings.parallelTestingEnabled = settings.parallelTestingEnabled
                runnerSettings.command = settings.command
                runnerSettings.suites = settings.suites.toMutableList()
                runnerSettings.groups = settings.groups.toMutableList()
                runnerSettings.excludeGroups = settings.excludeGroups.toMutableList()
                runnerSettings.legacyGroup = settings.legacyGroup
                runnerSettings.legacyExcludeGroup = settings.legacyExcludeGroup
                runnerSettings.legacySuite = settings.legacySuite
                runnerSettings.legacyTestoType = settings.legacyTestoType
                runnerSettings.parallel = settings.parallel
                runnerSettings.testoTypes = settings.testoTypes.toMutableList()
                runnerSettings.coverageClover = settings.coverageClover
                runnerSettings.coverageCobertura = settings.coverageCobertura
                runnerSettings.coverageXml = settings.coverageXml
                runnerSettings.coverageLevel = settings.coverageLevel
                runnerSettings.coverageOptions = settings.coverageOptions
                runnerSettings.turbocovCollectPaths = settings.turbocovCollectPaths
                runnerSettings.logHtml = settings.logHtml
                runnerSettings.logJunit = settings.logJunit
                runnerSettings.copyInfectionFrom(settings)
                runnerSettings.binaryPath = settings.binaryPath
                runnerSettings.interpreterId = settings.interpreterId
                runnerSettings.migrateLegacyNames()
            }

            return runnerSettings
        }
    }
}
