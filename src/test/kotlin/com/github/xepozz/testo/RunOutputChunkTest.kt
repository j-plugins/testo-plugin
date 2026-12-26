package com.github.xepozz.testo

import com.github.xepozz.testo.tests.console.runOutputChunk
import com.intellij.execution.process.ProcessOutputTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RunOutputChunkTest {

    @Test
    fun stdoutKeepsTheTextWithoutALevel() {
        val chunk = runOutputChunk(" PHP: 8.2.30 (cli, memory: 2G)\n", ProcessOutputTypes.STDOUT)

        assertEquals(" PHP: 8.2.30 (cli, memory: 2G)\n", chunk?.text)
        assertNull(chunk?.level)
    }

    @Test
    fun stderrIsMarkedAsStderr() {
        val chunk = runOutputChunk("PHP Fatal error:  Cannot declare class Foo\n", ProcessOutputTypes.STDERR)

        assertEquals("stderr", chunk?.level)
    }

    @Test
    fun systemLinesAndEmptyTextAreSkipped() {
        assertNull(runOutputChunk("Process finished with exit code 255\n", ProcessOutputTypes.SYSTEM))
        assertNull(runOutputChunk("", ProcessOutputTypes.STDOUT))
    }
}
