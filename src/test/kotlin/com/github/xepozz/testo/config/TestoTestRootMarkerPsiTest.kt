package com.github.xepozz.testo.config

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/**
 * Marking a suite's folders as test sources, through whichever PHP implementation is built. The light project's
 * content root `/src` is a source root of its own, which would leave nothing to mark, so it is a plain content root
 * for the length of each test.
 */
class TestoTestRootMarkerPsiTest : BasePlatformTestCase() {
    private val marker get() = TestoTestRootMarker.getInstance(project)
    private lateinit var contentRoot: VirtualFile

    override fun setUp() {
        super.setUp()
        contentRoot = ModuleRootManager.getInstance(module).contentRoots.single()
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.contentEntries.forEach { entry -> entry.sourceFolders.forEach(entry::removeSourceFolder) }
        }
        listOf("tests/Unit/FooTest.php", "tests/Feature/BarTest.php", "lib/Lib.php", "other/Other.php")
            .forEach { myFixture.addFileToProject(it, "<?php") }
    }

    override fun tearDown() {
        try {
            TestoTestRootSettings.setHandled(project, emptySet())
            TestoTestRootSettings.setEnabled(project, true)
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.contentEntries.forEach { entry ->
                    entry.sourceFolders.forEach(entry::removeSourceFolder)
                    entry.addSourceFolder(contentRoot, false)
                }
            }
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun config(suites: String) {
        val text = """
            <?php
            use Testo\Application\Config\ApplicationConfig;
            use Testo\Application\Config\FinderConfig;
            use Testo\Application\Config\SuiteConfig;

            return new ApplicationConfig(
                src: new FinderConfig(include: ['lib']),
                suites: [$suites],
            );
        """.trimIndent()
        // The fixture creates a file but never rewrites one.
        contentRoot.findChild(TestoTestRootMarker.CONFIG_NAME)?.let { WriteAction.runAndWait<Throwable> { it.delete(this) } }
        myFixture.addFileToProject(TestoTestRootMarker.CONFIG_NAME, text)
    }

    private fun pass(): List<String> {
        val pass = ReadAction.compute<TestoTestRootMarker.Pass, Throwable> { marker.collect() }
        return marker.apply(pass).map(::relative)
    }

    private fun relative(file: VirtualFile) = file.path.removePrefix(contentRoot.path + "/")

    private fun testRoots(): List<String> = ModuleRootManager.getInstance(module).contentEntries
        .flatMap { it.sourceFolders.toList() }
        .filter { it.isTestSource }
        .mapNotNull { it.file?.let(::relative) }
        .sorted()

    private fun folder(path: String) = contentRoot.findFileByRelativePath(path)!!

    fun testMarksTheSuitesFoldersButNotTheSources() {
        config(
            """
            new SuiteConfig('Unit', ['tests/Unit', 'missing']),
            new SuiteConfig('Feature', new FinderConfig(include: [__DIR__ . '/tests/Feature'], exclude: ['other'])),
            """
        )

        assertEquals(listOf("tests/Feature", "tests/Unit"), pass())
        assertEquals(listOf("tests/Feature", "tests/Unit"), testRoots())
        assertTrue(ProjectFileIndex.getInstance(project).isInTestSourceContent(folder("tests/Unit/FooTest.php")))
        assertFalse(ProjectFileIndex.getInstance(project).isInTestSourceContent(folder("lib")))
    }

    fun testLeavesFoldersUnderARootOrOfAnotherKind() {
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.contentEntries.single().addSourceFolder(folder("tests"), true)
            model.contentEntries.single().addSourceFolder(folder("other"), false)
        }
        config("new SuiteConfig('Unit', ['tests/Unit', 'other']),")

        assertEquals(emptyList<String>(), pass())
        assertEquals(listOf("tests"), testRoots())
    }

    fun testAFolderUnmarkedByHandStaysUnmarkedUntilItLeavesTheConfig() {
        config("new SuiteConfig('Unit', ['tests/Unit']),")
        assertEquals(listOf("tests/Unit"), pass())

        marker.unmark(listOf(folder("tests/Unit")))
        assertEquals(emptyList<String>(), testRoots())
        assertEquals(emptyList<String>(), pass())

        config("new SuiteConfig('Feature', ['tests/Feature']),")
        assertEquals(listOf("tests/Feature"), pass())

        config("new SuiteConfig('Unit', ['tests/Unit']),")
        assertEquals(listOf("tests/Unit"), pass())
    }

    fun testAFolderThatCouldNotBeMarkedIsTriedAgain() {
        config("new SuiteConfig('Unit', ['tests/Unit']),")
        val pass = ReadAction.compute<TestoTestRootMarker.Pass, Throwable> { marker.collect() }
        // The roots change between the read and the write: the folder becomes a source root, and is left alone.
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.contentEntries.single().addSourceFolder(folder("tests/Unit"), false)
        }
        assertEquals(emptyList<VirtualFile>(), marker.apply(pass))

        ModuleRootModificationUtil.updateModel(module) { model ->
            model.contentEntries.single().let { entry -> entry.sourceFolders.forEach(entry::removeSourceFolder) }
        }
        assertEquals(listOf("tests/Unit"), pass())
    }

    private fun packageConfig(directory: String) {
        myFixture.addFileToProject("$directory/tests/PkgTest.php", "<?php")
        myFixture.addFileToProject(
            "$directory/testo.php",
            "<?php\nreturn new \\Testo\\Application\\Config\\SuiteConfig('Pkg', [__DIR__ . '/tests']);",
        )
    }

    fun testAConfigOfAnInstalledPackageMarksNothing() {
        myFixture.addFileToProject("composer.json", """{"name": "app/app"}""")
        packageConfig("vendor/pkg")

        assertEquals(emptyList<String>(), pass())
        assertEquals(emptyList<String>(), testRoots())
    }

    fun testTheVendorDirIsTheOneComposerJsonSets() {
        myFixture.addFileToProject("composer.json", """{"config": {"vendor-dir": "deps"}}""")
        packageConfig("deps/pkg")
        packageConfig("vendor/pkg")

        assertEquals(listOf("vendor/pkg/tests"), pass())
    }

    fun testUndoTakesBackOnlyWhatThePassAdded() {
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.contentEntries.single().addSourceFolder(folder("other"), true)
        }
        config("new SuiteConfig('Unit', ['tests/Unit', 'tests/Feature']),")
        val marked = pass().map(::folder)

        marker.unmark(marked)

        assertEquals(listOf("other"), testRoots())
    }
}
