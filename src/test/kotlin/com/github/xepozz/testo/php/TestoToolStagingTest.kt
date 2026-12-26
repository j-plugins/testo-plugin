package com.github.xepozz.testo.php

import com.intellij.openapi.util.io.NioFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

class TestoToolStagingTest {
    private val base = Files.createTempDirectory("testo-staging")
    private val roots = TestoToolStaging.roots(base.resolve("project").toString(), base.resolve("project/app").toString())
    private val idea = roots[0]
    private val workDir = roots[1]
    private val grace = 24L * 60 * 60 * 1000
    private val now = System.currentTimeMillis()

    @After
    fun deleteBase() = NioFiles.deleteRecursively(base)

    @Test
    fun `the roots are the project's idea and then the working directory`() {
        assertEquals(base.resolve("project/.idea/testo/staging"), idea)
        assertEquals(base.resolve("project/app/.testo-staging"), workDir)
    }

    @Test
    fun `a copy made by a session that has ended is swept once older than the grace`() {
        val stale = leftBehind(idea, (now - grace - 1).toString())
        val recent = leftBehind(idea, (now - grace).toString())

        TestoToolStaging.sweep(roots, now, grace)

        assertFalse(Files.exists(stale))
        assertTrue(Files.isRegularFile(recent.resolve("index.xml")))
    }

    @Test
    fun `a copy this session still holds is kept however old`() {
        val held = TestoToolStaging.create(workDir, (now - 2 * grace).toString())

        TestoToolStaging.sweep(roots, now, grace)

        assertTrue(Files.isDirectory(held))
        TestoToolStaging.release(held)
    }

    @Test
    fun `a name that carries no start is dated by its modification time`() {
        val old = leftBehind(workDir, "mutation-123456")
        Files.setLastModifiedTime(old, FileTime.fromMillis(now - grace - 1))
        val fresh = leftBehind(workDir, "mutation-654321")
        Files.setLastModifiedTime(fresh, FileTime.fromMillis(now - 1))

        TestoToolStaging.sweep(roots, now, grace)

        assertFalse(Files.exists(old))
        assertTrue(Files.isDirectory(fresh))
    }

    @Test
    fun `a root left with only its gitignore is removed`() {
        leftBehind(workDir, (now - grace - 1).toString())

        TestoToolStaging.sweep(roots, now, grace)

        assertFalse(Files.exists(workDir))
    }

    @Test
    fun `sweeping roots that do not exist does nothing`() {
        TestoToolStaging.sweep(roots, now, grace)

        assertFalse(Files.exists(base.resolve("project")))
    }

    @Test
    fun `a taken name gets a suffix that still dates the copy`() {
        val first = TestoToolStaging.create(idea, "1735000000000")
        val second = TestoToolStaging.create(idea, "1735000000000")

        assertEquals("1735000000000-1", second.fileName.toString())
        assertEquals(1735000000000L, TestoToolStaging.stagedAt(second.fileName.toString()))
        assertEquals("*\n", Files.readString(idea.resolve(".gitignore")))
        TestoToolStaging.release(first)
        assertTrue(Files.isDirectory(second))
        TestoToolStaging.release(second)
        assertFalse(Files.exists(idea))
    }

    @Test
    fun `only a start in epoch millis dates a copy by its name`() {
        assertEquals(1735000000000L, TestoToolStaging.stagedAt("1735000000000"))
        assertNull(TestoToolStaging.stagedAt("run"))
        assertNull(TestoToolStaging.stagedAt("mutation-1735000000000"))
    }

    /** A copy as an earlier session left it: on disk, held by nobody. */
    private fun leftBehind(root: Path, name: String): Path {
        val dir = TestoToolStaging.create(root, name)
        TestoToolStaging.release(dir)
        Files.createDirectories(dir)
        Files.writeString(root.resolve(".gitignore"), "*\n")
        Files.writeString(dir.resolve("index.xml"), "<phpunit/>")
        return dir
    }
}
