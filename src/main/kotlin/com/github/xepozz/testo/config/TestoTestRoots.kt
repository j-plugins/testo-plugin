package com.github.xepozz.testo.config

import com.google.gson.JsonParser
import com.intellij.openapi.util.io.FileUtil

/** What the project's roots already say about a folder a suite's location names. */
enum class TestoTestRootState {
    /** In content, not excluded, under no source root: can be marked. */
    MARKABLE,

    /** A test source or test resource root, or inside one. */
    TEST,

    /** A source or resource root of another kind, or inside one: the user's choice, left alone. */
    OTHER_ROOT,

    /** Missing, not a folder, excluded or outside every content root. */
    UNAVAILABLE,
}

/**
 * One marking pass, decided.
 *
 * @property toMark the folders to mark as test sources, none inside another.
 * @property handled what to remember for the next pass (see [planTestRoots]).
 */
class TestoTestRootPlan(val toMark: List<String>, val handled: Set<String>) {
    /**
     * What to remember once only [marked] of [toMark] got marked: a folder that failed, and every location inside
     * it that its root was to cover, stays unhandled so the next pass tries again.
     */
    fun handledAfter(marked: Collection<String>): Set<String> {
        val failed = toMark - marked.toSet()
        return handled.filterTo(mutableSetOf()) { path -> failed.none { isAtOrUnder(path, it) } }
    }
}

/**
 * Which suite locations to mark as test source roots, given what was [handled] before.
 *
 * A location is handled once it is marked, or found a root already: a pass never marks a handled location again,
 * so a test root the user removed by hand stays removed. A location leaves the handled set when it leaves every
 * config, so it is marked again once it comes back. An unavailable location is not handled: it is looked at again
 * when it appears. Of nested locations only the outermost is marked: its root covers the others.
 *
 * Paths are system-independent and canonical, as [TestoConfigPaths.resolve] gives them.
 */
fun planTestRoots(
    locations: Collection<String>,
    handled: Set<String>,
    stateOf: (String) -> TestoTestRootState,
): TestoTestRootPlan {
    val current = locations.toSet()
    val states = current.associateWith(stateOf)
    val markable = current.filter { it !in handled && states[it] == TestoTestRootState.MARKABLE }
    val toMark = markable.filter { path -> markable.none { it != path && isUnder(path, it) } }.sorted()
    val nowHandled = handled.filterTo(mutableSetOf()) { it in current }
    nowHandled += current.filter { states[it] == TestoTestRootState.TEST || states[it] == TestoTestRootState.OTHER_ROOT }
    nowHandled += markable
    return TestoTestRootPlan(toMark, nowHandled)
}

private fun isUnder(path: String, ancestor: String): Boolean =
    path.startsWith(ancestor.trimEnd('/') + "/")

/**
 * The vendor directory of the Composer project in [projectDirectory], as its `composer.json` text sets it in
 * `config.vendor-dir`, else `vendor`; a relative one is relative to [projectDirectory]. A file it cannot read
 * answers the default too: Composer itself would not get far with it, and a wrong answer only lets a config through.
 */
fun composerVendorDir(projectDirectory: String, composerJson: String): String {
    val configured = runCatching {
        JsonParser.parseString(composerJson).asJsonObject
            .getAsJsonObject("config")?.get("vendor-dir")?.takeIf { it.isJsonPrimitive }?.asString
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "vendor"
    val path = if (TestoConfigPaths.isAbsolute(configured)) configured else "${projectDirectory.trimEnd('/', '\\')}/$configured"
    return FileUtil.toCanonicalPath(FileUtil.toSystemIndependentName(path)).trimEnd('/')
}

/** Whether [path] is [directory] or lies under it; both system-independent. */
fun isAtOrUnder(path: String, directory: String): Boolean = path == directory || isUnder(path, directory)
