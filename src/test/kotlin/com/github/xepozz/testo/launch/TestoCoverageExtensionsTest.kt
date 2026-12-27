package com.github.xepozz.testo.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TestoCoverageExtensionsTest {

    @Test
    fun turbocovAloneIsReady() {
        assertEquals(TestoCoverageExtensionCheck.Ready, TestoCoverageExtensions.checkTurbocov(setOf("core", "turbocov"), "PHP 8.4"))
    }

    @Test
    fun aMissingTurbocovRefusesTheRun() {
        val check = TestoCoverageExtensions.checkTurbocov(setOf("core", "pcov"), "PHP 8.4")

        check as TestoCoverageExtensionCheck.Refused
        assertTrue(check.message, check.message.contains("turbocov is not loaded in the PHP of PHP 8.4"))
    }

    @Test
    fun xdebugOrPcovBesideTurbocovWarns() {
        val check = TestoCoverageExtensions.checkTurbocov(setOf("turbocov", "Xdebug", "pcov"), "PHP 8.4")

        check as TestoCoverageExtensionCheck.Warned
        assertTrue(check.message, check.message.contains("Xdebug and PCOV loaded next to turbocov"))
    }

    @Test
    fun extensionNamesAreMatchedInAnyCase() {
        assertEquals(TestoCoverageExtensionCheck.Ready, TestoCoverageExtensions.checkTurbocov(setOf("TurboCov"), "PHP"))
    }
}
