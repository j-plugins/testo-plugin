package com.github.xepozz.testo.openide

import com.github.xepozz.testo.launch.TestoConfiguration
import com.github.xepozz.testo.openide.tests.actions.TestoRerunFailedTestsAction
import com.github.xepozz.testo.openide.tests.run.TestoProgramRunner
import com.github.xepozz.testo.php.TestoPhp
import com.github.xepozz.testo.runs.TestoRunArchiver.withConfiguration
import com.github.xepozz.testo.runs.TestoRunManifest
import com.github.xepozz.testo.runs.TestoRunReplayProfile
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Path

class TestoRerunFailedRunnerTest : BasePlatformTestCase() {
    private val executor get() = DefaultRunExecutor.getRunExecutorInstance()

    private fun configuration() =
        TestoPhp.getInstance().configurationFactory().createTemplateConfiguration(project) as TestoConfiguration

    fun testAReplayedTabRerunsThroughTheTestoRunner() {
        val replay = TestoRunReplayProfile(project, Path.of("run"), TestoRunManifest().withConfiguration(configuration()))
        val environment = ExecutionEnvironmentBuilder.create(project, executor, replay).build()
        assertFalse(environment.runner is TestoProgramRunner)

        val rerouted = TestoRerunFailedTestsAction.throughTestoRunner(environment)

        assertInstanceOf(rerouted?.runner, TestoProgramRunner::class.java)
        assertSame(replay, rerouted!!.runProfile)
    }

    fun testALiveTabKeepsItsRunner() {
        val environment = ExecutionEnvironmentBuilder.create(project, executor, configuration()).build()

        assertNull(TestoRerunFailedTestsAction.throughTestoRunner(environment))
    }
}
