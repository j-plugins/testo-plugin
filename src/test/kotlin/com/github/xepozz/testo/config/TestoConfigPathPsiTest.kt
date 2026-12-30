package com.github.xepozz.testo.config

import com.github.xepozz.testo.php.TestoPhp
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.SyntaxTraverser
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * Paths of a Testo config's file system scope, through whichever PHP implementation is built: which literals are
 * such paths, what they resolve to, what completion offers in them and when a missing one is reported.
 * The config is `/src/testo.php` of the light project, so a relative path starts from `/src`.
 */
class TestoConfigPathPsiTest : BasePlatformTestCase() {
    private val php get() = TestoPhp.getInstance()

    override fun setUp() {
        super.setUp()
        listOf(
            "tests/Unit/FooTest.php",
            "tests/Unit/BarTest.php",
            "tests/Unit/Sub/BazTest.php",
            "tests/Unit/Deep/QuxTest.php",
            "tests/Fixtures/data.php",
        ).forEach { myFixture.addFileToProject(it, "<?php") }
    }

    private fun config(body: String): PsiFile = myFixture.configureByText(
        "testo.php",
        "<?php\nuse Testo\\Application\\Config\\FinderConfig;\nuse Testo\\Application\\Config\\SuiteConfig;\n\n$body",
    )

    private fun pathsIn(file: PsiFile): List<Triple<String, TestoConfigPathKind, Boolean>> =
        SyntaxTraverser.psiTraverser(file).mapNotNull { php.configPathAt(it) }
            .map { Triple(it.value, it.kind, it.afterDir) }
            .toList()

    fun testEntriesOfNamedAndPositionalLists() {
        val file = config(
            """
            return [
                new FinderConfig(include: ['tests/Unit'], exclude: ["tests/Fixtures"]),
                new FinderConfig(['src'], ['vendor']),
                new FinderConfig(exclude: ['a'], include: ['b']),
                new FinderConfig(exclude: ['only']),
                new SuiteConfig('Unit', ['tests/Unit', 'key' => 'tests']),
                new SuiteConfig(name: 'Unit', location: [__DIR__ . '/tests', __dir__ . "/lib"]),
                new \Testo\Application\Config\FinderConfig(include: ['fq']),
            ];
            """.trimIndent()
        )

        val include = TestoConfigPathKind.INCLUDE
        val exclude = TestoConfigPathKind.EXCLUDE
        assertEquals(
            listOf(
                Triple("tests/Unit", include, false),
                Triple("tests/Fixtures", exclude, false),
                Triple("src", include, false),
                Triple("vendor", exclude, false),
                Triple("a", exclude, false),
                Triple("b", include, false),
                Triple("only", exclude, false),
                Triple("tests/Unit", include, false),
                Triple("tests", include, false),
                Triple("/tests", include, true),
                Triple("/lib", include, true),
                Triple("fq", include, false),
            ),
            pathsIn(file),
        )
    }

    fun testOnlyASuitesLocationIsATestLocation() {
        val file = config(
            """
            return new \Testo\Application\Config\ApplicationConfig(
                src: new FinderConfig(include: ['src'], exclude: ['src/Old']),
                suites: [
                    new SuiteConfig('List', ['tests/Unit']),
                    new SuiteConfig(name: 'Named', location: [__DIR__ . '/tests/Feature']),
                    new SuiteConfig('Finder', new FinderConfig(['tests/Finder'], ['tests/Finder/Skip'])),
                    new SuiteConfig(location: new FinderConfig(exclude: ['tests/Gone'], include: ['tests/Named']), name: 'N'),
                    new SuiteConfig('Plugins', ['tests/Plugins'], [new FinderConfig(['not/a/location'])]),
                ],
            );
            """.trimIndent()
        )

        val locations = SyntaxTraverser.psiTraverser(file).mapNotNull { php.configPathAt(it) }
            .map { it.value to it.testLocation }
            .toList()

        assertEquals(
            listOf(
                "src" to false,
                "src/Old" to false,
                "tests/Unit" to true,
                "/tests/Feature" to true,
                "tests/Finder" to true,
                "tests/Finder/Skip" to false,
                "tests/Gone" to false,
                "tests/Named" to true,
                "tests/Plugins" to true,
                "not/a/location" to false,
            ),
            locations,
        )
    }

    fun testEntriesThatAreNotLiteralPathsGetNothing() {
        val file = config(
            """
            ${'$'}dir = 'tests';
            return [
                new FinderConfig(include: [${'$'}dir, getcwd(), "${'$'}dir/Unit", __DIR__ . ${'$'}dir, ${'$'}dir . '/Unit']),
                new FinderConfig(include: [['nested']], exclude: paths()),
                new FinderConfig(include: ['a' . __DIR__], exclude: [__DIR__ . '/a' . '/b']),
                new SuiteConfig('Unit', new FinderConfig(), ['plugin']),
                new SuiteConfig(name: 'Unit', location: ${'$'}dir),
                new \Other\FinderConfig(include: ['other']),
                ['tests'],
            ];
            """.trimIndent()
        )

        assertEquals(emptyList<Any>(), pathsIn(file))
    }

    fun testSegmentsResolveToTheFolderOrFile() {
        config("return new FinderConfig(include: ['tests/Unit/FooTest.php'], exclude: [__DIR__ . '/tests/Fixtures']);")

        val text = myFixture.file.text
        fun resolvedAt(anchor: String) =
            myFixture.file.findReferenceAt(text.indexOf(anchor) + 1)?.resolve()

        assertEquals("Unit", (resolvedAt("Unit/") as PsiDirectory).name)
        assertEquals("FooTest.php", (resolvedAt("FooTest") as PsiFile).name)
        assertEquals("Fixtures", (resolvedAt("Fixtures") as PsiDirectory).name)
    }

    fun testCompletionOffersFoldersAndFilesUnderThePrefix() {
        config("return new FinderConfig(include: ['tests/Unit/<caret>']);")

        val offered = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()

        assertTrue(offered.toString(), offered.containsAll(listOf("Sub", "Deep", "FooTest.php", "BarTest.php")))
    }

    fun testCompletionInExcludeOffersFoldersOnly() {
        config("return new FinderConfig(exclude: ['tests/Unit/<caret>']);")

        val offered = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()

        assertEquals(setOf("Sub", "Deep"), offered.toSet())
    }

    fun testCompletionAfterDirStartsFromTheConfigDirectory() {
        config("return new SuiteConfig('Unit', [__DIR__ . '/tests/<caret>']);")

        val offered = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()

        assertTrue(offered.toString(), offered.containsAll(listOf("Unit", "Fixtures")))
    }

    fun testMissingPathIsReportedInTestosWords() {
        myFixture.enableInspections(TestoConfigPathInspection())
        config(
            """
            return new FinderConfig(
                include: ['tests/Unit', '<warning descr="File or directory not found: /src/missing">missing</warning>'],
                exclude: [__DIR__ . '<warning descr="File or directory not found: /src/tests/gone">/tests/gone</warning>'],
            );
            """.trimIndent()
        )

        myFixture.checkHighlighting()
    }

    fun testReportGoesAwayOnceThePathExists() {
        myFixture.enableInspections(TestoConfigPathInspection())
        config("return new FinderConfig(include: ['later']);")
        assertEquals(listOf("File or directory not found: /src/later"), warnings())

        myFixture.addFileToProject("later/Test.php", "<?php")

        assertEquals(emptyList<String>(), warnings())
    }

    private fun warnings(): List<String> = myFixture.doHighlighting()
        .filter { it.severity == HighlightSeverity.WARNING }
        .mapNotNull(HighlightInfo::getDescription)
        .filter { it.startsWith("File or directory") }
}
