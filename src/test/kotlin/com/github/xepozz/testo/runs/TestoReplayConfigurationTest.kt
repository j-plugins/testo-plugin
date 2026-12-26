package com.github.xepozz.testo.runs

import com.github.xepozz.testo.launch.TestoConfiguration
import com.github.xepozz.testo.php.TestoPhp
import com.github.xepozz.testo.runs.TestoRunArchiver.withConfiguration
import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.configurations.WrappingRunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Path

class TestoReplayConfigurationTest : BasePlatformTestCase() {
    private class Replayed(val environment: ExecutionEnvironment, val result: DefaultExecutionResult) {
        val view get() = result.executionConsole as SMTRunnerConsoleView
        val rerunFailed get() = result.restartActions.single() as AbstractRerunFailedTestsAction
    }

    // The public accessor exists only from 262; 252 has the same profile behind the protected getRunProfile.
    private fun runProfileOf(action: AbstractRerunFailedTestsAction, environment: ExecutionEnvironment): Any? {
        val method = listOf("getRunProfileTestAccessor", "getRunProfile").firstNotNullOf { name ->
            runCatching { AbstractRerunFailedTestsAction::class.java.getDeclaredMethod(name, ExecutionEnvironment::class.java) }.getOrNull()
        }
        method.isAccessible = true
        return method.invoke(action, environment)
    }

    private fun replay(archived: TestoConfiguration): Replayed {
        val replay = TestoRunReplayProfile(project, Path.of("run"), TestoRunManifest().withConfiguration(archived))
        val executor = DefaultRunExecutor.getRunExecutorInstance()
        val environment = ExecutionEnvironmentBuilder.create(project, executor, replay).build()
        val result = replay.getState(executor, environment).execute(executor, environment.runner) as DefaultExecutionResult
        Disposer.register(testRootDisposable, result.executionConsole)
        return Replayed(environment, result)
    }

    fun testAReplayedTabRerunsItsFailedTestsWithTheArchivedConfiguration() {
        val archived = TestoPhp.getInstance().configurationFactory().createTemplateConfiguration(project) as TestoConfiguration
        archived.selection = archived.selection.copy(testRunnerOptions = "-q --teamcity --stop-on-failure")
        val replayed = replay(archived)
        val failed = SMTestProxy("sum", false, "php_qn:///src/CalcTest.php::\\App\\CalcTest::sum")
        replayed.view.resultsViewer.testsRootNode.addChild(failed)
        failed.setStarted()
        failed.setTestFailed("boom", null, false)

        val rerun = runProfileOf(replayed.rerunFailed, replayed.environment)

        val configuration = (rerun as WrappingRunConfiguration<*>).peer as TestoConfiguration
        assertEquals("-q --teamcity --stop-on-failure", configuration.selection.testRunnerOptions)
        assertEquals(listOf("\\App\\CalcTest::sum"), configuration.selection.rerunFilters)
    }
}
