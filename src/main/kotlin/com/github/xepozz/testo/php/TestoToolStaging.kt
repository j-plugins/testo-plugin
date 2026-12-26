package com.github.xepozz.testo.php

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.NioFiles
import java.nio.file.Files
import java.nio.file.Path

/**
 * Project-local copies of a tool's inputs, for an interpreter that cannot see the IDE system dir. The launch that made a
 * copy deletes it; a copy no live launch holds (the IDE closed while the tool ran, a stop never confirmed) is left for
 * [sweep], which a later launch runs once the copy is old enough that no process can still be reading it.
 *
 * Creating, releasing and sweeping are serialized: a root is removed only while no copy is being made in it.
 */
object TestoToolStaging {
    private const val GITIGNORE = ".gitignore"
    private val STAGED_AT = Regex("""(\d{10,})(-\d+)?""")
    private val held = HashSet<Path>()

    /** Where a copy may go, in order: the project's `.idea`, then the working directory. */
    fun roots(basePath: String?, workingDirectory: String?): List<Path> = listOfNotNull(
        basePath?.let { Path.of(it, ".idea", "testo", "staging") },
        workingDirectory?.let { Path.of(it, ".testo-staging") },
    )

    /**
     * A new, empty, held directory under [root] named [name], with a suffix when that name is taken. A name that is the
     * launch's start in epoch millis dates the copy for [sweep]; any other is dated by its modification time. The root
     * gets a `.gitignore` that ignores everything in it.
     */
    @Synchronized
    fun create(root: Path, name: String): Path {
        Files.createDirectories(root)
        Files.writeString(root.resolve(GITIGNORE), "*\n")
        val base = FileUtil.sanitizeFileName(name)
        var unique = base
        var suffix = 0
        while (Files.exists(root.resolve(unique))) unique = "$base-${++suffix}"
        val dir = Files.createDirectory(root.resolve(unique)).toAbsolutePath().normalize()
        held.add(dir)
        return dir
    }

    /** Deletes a copy [create] made, and its root once nothing but the `.gitignore` is left in it. */
    @Synchronized
    fun release(dir: Path) {
        val path = dir.toAbsolutePath().normalize()
        try {
            NioFiles.deleteRecursively(path)
        } finally {
            held.remove(path)
        }
        runCatching { removeIfUnused(path.parent) }
    }

    /**
     * Deletes every copy under [roots] that no launch of this session holds and that was made more than [staleAfterMs]
     * before [now]. Blocking; call off the EDT.
     */
    @Synchronized
    fun sweep(roots: List<Path>, now: Long, staleAfterMs: Long) {
        for (root in roots.map { it.toAbsolutePath().normalize() }.distinct()) {
            if (!Files.isDirectory(root)) continue
            val entries = runCatching { Files.list(root).use { it.toList() } }.getOrDefault(emptyList())
            for (entry in entries) {
                if (entry.fileName.toString() == GITIGNORE || entry in held) continue
                val madeAt = stagedAt(entry.fileName.toString())
                    ?: runCatching { Files.getLastModifiedTime(entry).toMillis() }.getOrNull()
                    ?: continue
                if (now - madeAt <= staleAfterMs) continue
                runCatching { NioFiles.deleteRecursively(entry) }
                    .onFailure { LOG.warn("Could not delete the stale staging copy $entry", it) }
            }
            runCatching { removeIfUnused(root) }
        }
    }

    /** When a copy named by [create] was made, in epoch millis; null for a name it did not give. */
    internal fun stagedAt(name: String): Long? = STAGED_AT.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()

    private fun removeIfUnused(root: Path) {
        if (held.any { it.startsWith(root) }) return
        val unused = Files.list(root).use { entries -> entries.allMatch { it.fileName.toString() == GITIGNORE } }
        if (unused) NioFiles.deleteRecursively(root)
    }

    private val LOG = Logger.getInstance(TestoToolStaging::class.java)
}
