package com.github.xepozz.testo.config

import com.github.xepozz.testo.TestoClasses
import com.github.xepozz.testo.tests.run.TestoRunPaths
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiElement

/** Which list of a Testo file system scope a path belongs to. */
enum class TestoConfigPathKind { INCLUDE, EXCLUDE }

/**
 * One path of a Testo config's file system scope, as written: a string literal, alone or after `__DIR__ .`, in a
 * list of [TestoConfigPathArguments.SLOTS]. A variable, a call or an interpolated string is no such path.
 *
 * @property literal the string literal; references and problems sit on it.
 * @property valueRange where [value] lies within [literal].
 * @property afterDir whether the literal is the right operand of `__DIR__ .`.
 * @property testLocation whether the path is where a suite's tests live (see [TestoConfigPathArguments.isTestLocation]).
 */
class TestoConfigPath(
    val literal: PsiElement,
    val valueRange: TextRange,
    val value: String,
    val afterDir: Boolean,
    val kind: TestoConfigPathKind,
    val testLocation: Boolean = false,
)

/** The constructor arguments of Testo's config classes that take file system paths. */
object TestoConfigPathArguments {
    class Slot(val classFqn: String, val name: String, val index: Int, val kind: TestoConfigPathKind)

    private val FINDER_INCLUDE = Slot(TestoClasses.FINDER_CONFIG, "include", 0, TestoConfigPathKind.INCLUDE)

    // A plain list here is handed to `new FinderConfig(include: …)`.
    private val SUITE_LOCATION = Slot(TestoClasses.SUITE_CONFIG, "location", 1, TestoConfigPathKind.INCLUDE)

    val SLOTS = listOf(
        FINDER_INCLUDE,
        Slot(TestoClasses.FINDER_CONFIG, "exclude", 1, TestoConfigPathKind.EXCLUDE),
        SUITE_LOCATION,
    )

    fun slotsOf(classFqn: String?): List<Slot> = SLOTS.filter { it.classFqn == classFqn }

    /** The slot an argument of `new <classFqn>` fills: by [name] when it is passed by name, else by [position]. */
    fun slotFor(classFqn: String?, name: String?, position: Int): Slot? =
        slotsOf(classFqn).firstOrNull { if (name != null) it.name == name else it.index == position }

    /**
     * Whether a path in [slot] names a suite's tests: a list given as a suite's location, or the include list of the
     * `new FinderConfig` given there, the slot that `new` itself fills being [enclosing]. Any other include, such as
     * the application's `src`, names sources.
     */
    fun isTestLocation(slot: Slot, enclosing: Slot?): Boolean =
        slot === SUITE_LOCATION || slot === FINDER_INCLUDE && enclosing === SUITE_LOCATION
}

object TestoConfigPaths {
    private val WINDOWS_ABSOLUTE = Regex("^[A-Za-z]:[/\\\\]")

    fun isAbsolute(path: String): Boolean =
        path.startsWith('/') || path.startsWith('\\') || WINDOWS_ABSOLUTE.containsMatchIn(path)

    /**
     * The directory Testo resolves a relative path against: its working directory, which the plugin cannot know
     * without a run, so it is taken the way a run picks it. The directory of the config itself when it is the
     * `testo.php` Testo finds in its working directory, else the project the Testo executable belongs to, else
     * the project root.
     */
    fun workingDirectory(
        configFilePath: String,
        executable: String?,
        basePath: String?,
        exists: (String) -> Boolean,
    ): String? = TestoRunPaths.resolveWorkingDirectory(
        customWorkingDirectory = null,
        configurationFilePath = configFilePath,
        executableRoot = {
            if (executable.isNullOrEmpty() || basePath == null) null
            else TestoRunPaths.projectRootOfExecutable(executable, basePath, exists)
        },
        fallback = { basePath },
    )

    /**
     * The local absolute path Testo checks for [value], normalized as in its «File or directory not found» message.
     * After `__DIR__ .` the literal is appended to [configDirectory] as PHP concatenates it; an absolute path is the
     * interpreter's own, made local by [toLocal]; anything else is relative to [workingDirectory]. Null when the
     * path cannot be placed on this machine: the directory is unknown, or no mapping covers the absolute path.
     */
    fun resolve(
        value: String,
        afterDir: Boolean,
        configDirectory: String,
        workingDirectory: String?,
        toLocal: (String) -> String? = { it },
    ): String? {
        val joined = when {
            afterDir -> configDirectory.trimEnd('/', '\\') + value
            isAbsolute(value) -> toLocal(value) ?: return null
            workingDirectory == null -> return null
            else -> workingDirectory.trimEnd('/', '\\') + "/" + value
        }
        return FileUtil.toCanonicalPath(FileUtil.toSystemIndependentName(joined)).let {
            if (it.length > 1) it.trimEnd('/') else it
        }
    }
}
