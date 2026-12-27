package com.github.xepozz.testo.config

import com.github.xepozz.testo.php.TestoPhp
import com.intellij.openapi.util.Condition
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceSet

/**
 * Paths of a Testo config's file system scope as references: a file or folder each segment names, completion of the
 * folders (and, outside `exclude`, the files) under the typed prefix. Every PHP implementation hands these out from its
 * string literals; the references are soft, so a missing path is reported once, by [TestoConfigPathInspection], in
 * Testo's own words.
 */
object TestoConfigPathReferences {
    private val WINDOWS_ROOT = Regex("^[A-Za-z]:[/\\\\]")

    fun of(element: PsiElement): Array<PsiReference> {
        val path = TestoPhp.getInstance().configPathAt(element) ?: return PsiReference.EMPTY_ARRAY
        val start = startOf(path) ?: return PsiReference.EMPTY_ARRAY
        val directory = PsiManager.getInstance(element.project).findDirectory(start.directory)
            ?: return PsiReference.EMPTY_ARRAY
        val text = path.value.substring(start.skipped)
        if (text.isEmpty()) return PsiReference.EMPTY_ARRAY
        return PathReferenceSet(
            text,
            path.literal,
            path.valueRange.startOffset + start.skipped,
            directory,
            directoriesOnly = path.kind == TestoConfigPathKind.EXCLUDE,
        ).allReferences.toList<PsiReference>().toTypedArray()
    }

    /** The absolute path Testo checks for [path], or null when the directory it is relative to is unknown. */
    fun resolvedPath(path: TestoConfigPath): String? {
        val configFile = configFileOf(path) ?: return null
        val configDirectory = configFile.parent?.path ?: return null
        val workingDirectory = if (path.afterDir || TestoConfigPaths.isAbsolute(path.value)) null
        else workingDirectoryOf(path, configFile)
        return TestoConfigPaths.resolve(path.value, path.afterDir, configDirectory, workingDirectory)
    }

    /** The file system that holds the config, where every path of it is looked up. */
    fun fileOf(path: TestoConfigPath, resolved: String): VirtualFile? =
        configFileOf(path)?.fileSystem?.findFileByPath(resolved)

    /** The folder whose children complete [typed], the part of [path]'s value before the caret. */
    fun folderOfPrefix(path: TestoConfigPath, typed: String): VirtualFile? {
        val separator = maxOf(typed.lastIndexOf('/'), typed.lastIndexOf('\\'))
        val folder = TestoConfigPath(path.literal, path.valueRange, typed.substring(0, separator + 1), path.afterDir, path.kind)
        val resolved = resolvedPath(folder) ?: return null
        return fileOf(folder, resolved)?.takeIf { it.isDirectory }
    }

    private class Start(val directory: VirtualFile, val skipped: Int)

    /** The directory the reference set starts from, and how many leading characters of the value name it. */
    private fun startOf(path: TestoConfigPath): Start? {
        val configFile = configFileOf(path) ?: return null
        val fileSystem = configFile.fileSystem
        val value = path.value
        return when {
            path.afterDir -> {
                // `__DIR__ . 'src'` is `<dir>src`, a sibling of the directory: no folder of it to complete in.
                if (!value.startsWith('/') && !value.startsWith('\\')) return null
                configFile.parent?.let { Start(it, 1) }
            }
            WINDOWS_ROOT.containsMatchIn(value) -> fileSystem.findFileByPath(value.substring(0, 3).replace('\\', '/'))
                ?.let { Start(it, 3) }
            value.startsWith('/') -> fileSystem.findFileByPath("/")?.let { Start(it, 1) }
            TestoConfigPaths.isAbsolute(value) -> null
            else -> workingDirectoryOf(path, configFile)?.let(fileSystem::findFileByPath)?.let { Start(it, 0) }
        }
    }

    private fun configFileOf(path: TestoConfigPath): VirtualFile? =
        path.literal.containingFile?.originalFile?.virtualFile

    private fun workingDirectoryOf(path: TestoConfigPath, configFile: VirtualFile): String? {
        val project = path.literal.project
        return TestoConfigPaths.workingDirectory(
            configFilePath = configFile.path,
            executable = TestoPhp.getInstance().testoExecutable(project),
            basePath = project.basePath,
            exists = { configFile.fileSystem.findFileByPath(it) != null },
        )
    }

    private class PathReferenceSet(
        text: String,
        element: PsiElement,
        startInElement: Int,
        private val start: PsiFileSystemItem,
        private val directoriesOnly: Boolean,
    ) : FileReferenceSet(text, element, startInElement, null, start.virtualFile.isCaseSensitive, false) {
        override fun computeDefaultContexts(): Collection<PsiFileSystemItem> = listOf(start)

        override fun isAbsolutePathReference(): Boolean = false

        override fun isSoft(): Boolean = true

        override fun getReferenceCompletionFilter(): Condition<PsiFileSystemItem> =
            if (directoriesOnly) DIRECTORY_FILTER else super.getReferenceCompletionFilter()
    }
}
