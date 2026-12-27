package com.github.xepozz.testo.launch

/** What a Coverage run makes of the PHP extensions loaded where it runs. */
sealed interface TestoCoverageExtensionCheck {
    data object Ready : TestoCoverageExtensionCheck

    /** The run would collect nothing: it is not started. */
    data class Refused(val message: String) : TestoCoverageExtensionCheck

    /** The run starts, with [message] printed above its output. */
    data class Warned(val message: String) : TestoCoverageExtensionCheck
}

object TestoCoverageExtensions {
    /**
     * Checks turbocov against [modules], the extensions loaded in the PHP of [environment] (any letter case). turbocov
     * cannot collect next to Xdebug or PCOV: Testo then falls back to another driver, or collects nothing.
     */
    fun checkTurbocov(modules: Set<String>, environment: String): TestoCoverageExtensionCheck {
        val loaded = modules.mapTo(HashSet()) { it.lowercase() }
        if ("turbocov" !in loaded) {
            return TestoCoverageExtensionCheck.Refused(
                "Cannot collect coverage: turbocov is not loaded in the PHP of $environment. " +
                    "Enable the turbocov extension there, or choose another engine in the configuration.",
            )
        }
        val conflicting = CONFLICTING.filterKeys { it in loaded }.values
        if (conflicting.isEmpty()) return TestoCoverageExtensionCheck.Ready
        return TestoCoverageExtensionCheck.Warned(
            "Testo: ${conflicting.joinToString(" and ")} loaded next to turbocov in the PHP of $environment. " +
                "turbocov cannot collect beside them: Testo falls back to another driver, or collects no coverage.",
        )
    }

    private val CONFLICTING = mapOf("xdebug" to "Xdebug", "pcov" to "PCOV")
}
