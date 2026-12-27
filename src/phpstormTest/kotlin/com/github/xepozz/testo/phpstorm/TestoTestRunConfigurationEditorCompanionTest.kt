package com.github.xepozz.testo.phpstorm

import com.github.xepozz.testo.launch.TestoCoverageDriver
import com.github.xepozz.testo.phpstorm.tests.run.TestoTestRunConfigurationEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic guard on the editor's static list of selectable coverage drivers (no Swing / no fixture is touched —
 * SUPPORTED_COVERAGE_DRIVERS is a plain List on the companion). Locks the supported set and its ordering so a UI tweak
 * cannot silently drop or reorder a driver.
 */
class TestoTestRunConfigurationEditorCompanionTest {

    @Test
    fun supportedDriversAreXdebugPcovTurbocovInOrder() {
        assertEquals(
            listOf(TestoCoverageDriver.XDEBUG, TestoCoverageDriver.PCOV, TestoCoverageDriver.TURBOCOV),
            TestoTestRunConfigurationEditor.SUPPORTED_COVERAGE_DRIVERS,
        )
    }

    @Test
    fun supportedDriversHaveNoDuplicates() {
        val drivers = TestoTestRunConfigurationEditor.SUPPORTED_COVERAGE_DRIVERS
        assertEquals(drivers.size, drivers.toSet().size)
    }

    @Test
    fun defaultRunnerCoverageDriverIsOffered() {
        // The applyEditorTo fallback and TestoRunnerSettings default are both XDEBUG; it must be selectable.
        assertTrue(TestoTestRunConfigurationEditor.SUPPORTED_COVERAGE_DRIVERS.contains(TestoCoverageDriver.XDEBUG))
    }
}
