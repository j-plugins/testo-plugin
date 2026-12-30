package com.github.xepozz.testo.config

import com.github.xepozz.testo.config.TestoTestRootState.MARKABLE
import com.github.xepozz.testo.config.TestoTestRootState.OTHER_ROOT
import com.github.xepozz.testo.config.TestoTestRootState.TEST
import com.github.xepozz.testo.config.TestoTestRootState.UNAVAILABLE
import org.junit.Assert.assertEquals
import org.junit.Test

class TestoTestRootsTest {
    private fun plan(
        handled: Set<String> = emptySet(),
        vararg states: Pair<String, TestoTestRootState>,
    ): TestoTestRootPlan = planTestRoots(states.map { it.first }, handled, states.toMap()::getValue)

    @Test
    fun `marks markable locations and remembers them`() {
        val plan = plan(states = arrayOf("/p/tests/Unit" to MARKABLE, "/p/tests/Feature" to MARKABLE))

        assertEquals(listOf("/p/tests/Feature", "/p/tests/Unit"), plan.toMark)
        assertEquals(setOf("/p/tests/Feature", "/p/tests/Unit"), plan.handled)
    }

    @Test
    fun `leaves roots alone and remembers them`() {
        val plan = plan(states = arrayOf("/p/tests" to TEST, "/p/src" to OTHER_ROOT))

        assertEquals(emptyList<String>(), plan.toMark)
        assertEquals(setOf("/p/tests", "/p/src"), plan.handled)
    }

    @Test
    fun `skips an unavailable location without remembering it`() {
        val plan = plan(states = arrayOf("/p/missing" to UNAVAILABLE))

        assertEquals(emptyList<String>(), plan.toMark)
        assertEquals(emptySet<String>(), plan.handled)
    }

    @Test
    fun `never marks a handled location again`() {
        val plan = plan(handled = setOf("/p/tests"), states = arrayOf("/p/tests" to MARKABLE))

        assertEquals(emptyList<String>(), plan.toMark)
        assertEquals(setOf("/p/tests"), plan.handled)
    }

    @Test
    fun `forgets a location that left the config, so it is marked when it comes back`() {
        val gone = plan(handled = setOf("/p/tests", "/p/old"), states = arrayOf("/p/tests" to TEST))
        assertEquals(setOf("/p/tests"), gone.handled)

        val back = plan(handled = gone.handled, states = arrayOf("/p/tests" to TEST, "/p/old" to MARKABLE))
        assertEquals(listOf("/p/old"), back.toMark)
    }

    @Test
    fun `marks only the outermost of nested locations`() {
        val plan = plan(states = arrayOf("/p/tests/Unit" to MARKABLE, "/p/tests" to MARKABLE, "/p/tests2" to MARKABLE))

        assertEquals(listOf("/p/tests", "/p/tests2"), plan.toMark)
        assertEquals(setOf("/p/tests", "/p/tests/Unit", "/p/tests2"), plan.handled)
    }

    @Test
    fun `a folder that failed to be marked is not remembered, nor what its root was to cover`() {
        val plan = plan(
            states = arrayOf(
                "/p/tests" to MARKABLE,
                "/p/tests/Unit" to MARKABLE,
                "/p/tests/Legacy" to TEST,
                "/p/spec" to MARKABLE,
                "/p/src" to OTHER_ROOT,
            )
        )

        assertEquals(setOf("/p/spec", "/p/src"), plan.handledAfter(listOf("/p/spec")))
        assertEquals(plan.handled, plan.handledAfter(plan.toMark))
    }

    @Test
    fun `the vendor dir is composer's default unless composer json sets one`() {
        assertEquals("/p/vendor", composerVendorDir("/p", """{"name": "a/b"}"""))
        assertEquals("/p/lib/deps", composerVendorDir("/p/", """{"config": {"vendor-dir": "lib/deps/"}}"""))
        assertEquals("/opt/deps", composerVendorDir("/p", """{"config": {"vendor-dir": "/opt/deps"}}"""))
        assertEquals("/p/vendor", composerVendorDir("/p", """{"config": {"vendor-dir": ["x"]}}"""))
        assertEquals("/p/vendor", composerVendorDir("/p", "not json"))
    }

    @Test
    fun `a path is at or under a directory only by whole segments`() {
        assertEquals(true, isAtOrUnder("/p/vendor/a/testo.php", "/p/vendor"))
        assertEquals(true, isAtOrUnder("/p/vendor", "/p/vendor"))
        assertEquals(false, isAtOrUnder("/p/vendors/testo.php", "/p/vendor"))
    }
}
