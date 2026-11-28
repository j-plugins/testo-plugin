package com.github.xepozz.testo.openide.tests.actions

import com.github.xepozz.testo.launch.TestoScope
import com.github.xepozz.testo.openide.tests.run.TestoProgramRunner
import com.github.xepozz.testo.openide.tests.run.TestoRunConfiguration
import com.github.xepozz.testo.tests.actions.testoRunProfile
import com.github.xepozz.testo.tests.console.TestoRunTarget
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ExecutionDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComponentContainer

/**
 * Reruns the failed tests of a run. Testo has no switch for that, so every failed leaf becomes an explicit `--filter`
 * selector, baked into a clone of the configuration: every runner — debug and coverage too — then builds the same
 * failed-only command.
 */
class TestoRerunFailedTestsAction(
    componentContainer: ComponentContainer,
    properties: SMTRunnerConsoleProperties,
) : AbstractRerunFailedTestsAction(componentContainer) {
    init {
        init(properties)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val rerouted = e.getData(ExecutionDataKeys.EXECUTION_ENVIRONMENT)?.let(::throughTestoRunner)
            ?: return super.actionPerformed(e)
        val context = SimpleDataContext.builder()
            .setParent(e.dataContext)
            .add(ExecutionDataKeys.EXECUTION_ENVIRONMENT, rerouted)
            .build()
        super.actionPerformed(e.withDataContext(context))
    }

    override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile? {
        val configuration = environment.testoRunProfile() as? TestoRunConfiguration ?: return null
        val clone = rerunConfiguration(configuration, failedFilters(configuration.project)) ?: return null
        return object : MyRunProfile(clone) {
            override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
                clone.getState(executor, environment)
        }
    }

    private fun failedFilters(project: Project): List<String> =
        getFailedTests(project)
            .asSequence()
            .filter { it.isLeaf }
            .mapNotNull { it.locationUrl }
            .mapNotNull(TestoRunTarget::filterOf)
            .distinct()
            .toList()

    companion object {
        /**
         * [environment] run by [TestoProgramRunner] instead, which prepares the process off the EDT; null when it already is.
         * The platform reruns with the tab's own runner, and a tab replayed from Test History is the platform's.
         */
        internal fun throughTestoRunner(environment: ExecutionEnvironment): ExecutionEnvironment? {
            if (environment.runner is TestoProgramRunner) return null
            val profile = environment.testoRunProfile() ?: return null
            val runner = ProgramRunner.getRunner(environment.executor.id, profile) as? TestoProgramRunner ?: return null
            return ExecutionEnvironmentBuilder(environment).runner(runner).build()
        }

        /** A clone of [configuration] running exactly [filters]; its scope is cleared so it narrows nothing more. */
        internal fun rerunConfiguration(configuration: TestoRunConfiguration, filters: List<String>): TestoRunConfiguration? {
            if (filters.isEmpty()) return null
            val clone = configuration.clone() as TestoRunConfiguration
            clone.selection = clone.selection.apply {
                rerunFilters = filters
                scope = TestoScope.CONFIGURATION_FILE
            }
            return clone
        }
    }
}
