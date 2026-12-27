package com.github.xepozz.testo.config

import com.github.xepozz.testo.TestoClasses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestoConfigPathsTest {
    @Test
    fun relativePathResolvesAgainstTheWorkingDirectory() {
        assertEquals("/app/tests/Unit", TestoConfigPaths.resolve("tests/Unit", false, "/app/config", "/app"))
        assertEquals("/app/tests", TestoConfigPaths.resolve("./tests/", false, "/app/config", "/app/"))
        assertEquals("/src", TestoConfigPaths.resolve("../src", false, "/app/config", "/app"))
    }

    @Test
    fun pathAfterDirIsAppendedToTheConfigDirectoryAsPhpConcatenates() {
        assertEquals("/app/config/tests", TestoConfigPaths.resolve("/tests", true, "/app/config", "/app"))
        assertEquals("/app/tests", TestoConfigPaths.resolve("/../tests", true, "/app/config", null))
        // `__DIR__ . 'tests'` names a sibling, `/app/configtests`, not a child.
        assertEquals("/app/configtests", TestoConfigPaths.resolve("tests", true, "/app/config", "/app"))
    }

    @Test
    fun absolutePathIsTakenAsItIs() {
        assertEquals("/opt/lib", TestoConfigPaths.resolve("/opt/lib/", false, "/app", "/app"))
        assertEquals("C:/work/tests", TestoConfigPaths.resolve("C:\\work\\tests", false, "/app", null))
    }

    @Test
    fun absolutePathOfARemoteInterpreterIsMadeLocalThroughItsMapping() {
        val mapping = { path: String -> if (path.startsWith("/app/")) "D:/work/project/" + path.removePrefix("/app/") else null }

        assertEquals("D:/work/project/src", TestoConfigPaths.resolve("/app/src", false, "D:/work/project", null, mapping))
    }

    @Test
    fun absolutePathNoMappingCoversIsUnresolved() {
        val mapping = { path: String -> if (path.startsWith("/app/")) "D:/work/project/" + path.removePrefix("/app/") else null }

        assertNull(TestoConfigPaths.resolve("/srv/shared", false, "D:/work/project", null, mapping))
        // `__DIR__ .` is the config's own directory on either side of the mapping, so it never asks for one.
        assertEquals("D:/work/project/tests", TestoConfigPaths.resolve("/tests", true, "D:/work/project", null) { null })
    }

    @Test
    fun relativePathWithoutAWorkingDirectoryIsUnresolved() {
        assertNull(TestoConfigPaths.resolve("tests", false, "/app", null))
    }

    @Test
    fun absoluteForms() {
        assertTrue(TestoConfigPaths.isAbsolute("/srv"))
        assertTrue(TestoConfigPaths.isAbsolute("D:/srv"))
        assertTrue(TestoConfigPaths.isAbsolute("D:\\srv"))
        assertFalse(TestoConfigPaths.isAbsolute("srv"))
        assertFalse(TestoConfigPaths.isAbsolute("D:srv"))
    }

    @Test
    fun workingDirectoryOfTestoPhpIsItsOwnDirectory() {
        val directory = TestoConfigPaths.workingDirectory("/app/testo.php", "/app/vendor/bin/testo", "/app") { false }
        assertEquals("/app", directory)
    }

    @Test
    fun workingDirectoryOfAnotherConfigIsTheProjectOfTheExecutable() {
        val existing = setOf("/app/sub/composer.json")
        val directory = TestoConfigPaths.workingDirectory(
            "/app/sub/config/ci.php",
            "/app/sub/vendor/bin/testo",
            "/app",
        ) { it in existing }
        assertEquals("/app/sub", directory)
    }

    @Test
    fun workingDirectoryFallsBackToTheProjectRoot() {
        assertEquals("/app", TestoConfigPaths.workingDirectory("/app/config/ci.php", null, "/app") { false })
        assertEquals("/app", TestoConfigPaths.workingDirectory("/app/config/ci.php", "/usr/bin/testo", "/app") { true })
    }

    @Test
    fun slotsOfTheConfigClasses() {
        assertEquals(
            listOf("include" to TestoConfigPathKind.INCLUDE, "exclude" to TestoConfigPathKind.EXCLUDE),
            TestoConfigPathArguments.slotsOf(TestoClasses.FINDER_CONFIG).map { it.name to it.kind },
        )
        assertEquals(listOf(1), TestoConfigPathArguments.slotsOf(TestoClasses.SUITE_CONFIG).map { it.index })
        assertTrue(TestoConfigPathArguments.slotsOf(TestoClasses.APPLICATION_CONFIG).isEmpty())
    }

    @Test
    fun aNamedArgumentFillsItsSlotByNameWhateverItsPosition() {
        val finder = TestoClasses.FINDER_CONFIG
        assertEquals(TestoConfigPathKind.EXCLUDE, TestoConfigPathArguments.slotFor(finder, "exclude", 0)?.kind)
        assertEquals(TestoConfigPathKind.INCLUDE, TestoConfigPathArguments.slotFor(finder, null, 0)?.kind)
        assertEquals(TestoConfigPathKind.EXCLUDE, TestoConfigPathArguments.slotFor(finder, null, 1)?.kind)
        assertNull(TestoConfigPathArguments.slotFor(finder, "other", 0))
        assertNull(TestoConfigPathArguments.slotFor(TestoClasses.SUITE_CONFIG, null, 0))
    }
}
