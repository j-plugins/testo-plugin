package com.github.xepozz.testo.tests.actions

import com.github.xepozz.testo.launch.TestoConfiguration
import com.github.xepozz.testo.php.TestoPhp
import com.github.xepozz.testo.runs.TestoRunArchiver.withConfiguration
import com.github.xepozz.testo.runs.TestoRunManifest
import com.github.xepozz.testo.runs.TestoRunReplayProfile
import com.github.xepozz.testo.tests.TestoConsoleProperties
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Path

class TestoEditConfigurationActionTest : BasePlatformTestCase() {
    private val executor get() = DefaultRunExecutor.getRunExecutorInstance()

    private lateinit var saved: RunnerAndConfigurationSettings

    override fun setUp() {
        super.setUp()
        val runManager = RunManager.getInstance(project)
        saved = runManager.createConfiguration("Unit", TestoPhp.getInstance().configurationFactory())
        runManager.addConfiguration(saved)
    }

    // The light project outlives the test: a configuration left in it would be found by the next one.
    override fun tearDown() {
        try {
            RunManager.getInstance(project).removeConfiguration(saved)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun liveProps(configuration: TestoConfiguration) =
        configuration.createTestConsoleProperties(executor) as TestoConsoleProperties

    private fun replayedProps(name: String): TestoConsoleProperties {
        val archived = TestoPhp.getInstance().configurationFactory().createTemplateConfiguration(project) as TestoConfiguration
        val manifest = TestoRunManifest(configurationName = name).withConfiguration(archived)
        val replay = TestoRunReplayProfile(project, Path.of("run"), manifest)
        val environment = ExecutionEnvironmentBuilder.create(project, executor, replay).build()
        val console = replay.getState(executor, environment).execute(executor, environment.runner)!!.executionConsole
        Disposer.register(testRootDisposable, console)
        return (console as SMTRunnerConsoleView).properties as TestoConsoleProperties
    }

    private fun settingsFor(props: TestoConsoleProperties) =
        props.runConfiguration()?.let { RunManager.getInstance(project).settingsOf(it) }

    private fun isEnabled(props: TestoConsoleProperties): Boolean {
        val event = TestActionEvent.createTestEvent()
        TestoEditConfigurationAction(props).update(event)
        return event.presentation.isEnabled
    }

    fun testALiveRunOpensItsOwnConfiguration() {
        val props = liveProps(saved.configuration as TestoConfiguration)

        assertSame(saved, settingsFor(props))
        assertTrue(isEnabled(props))
    }

    fun testARerunFailedCloneOpensTheConfigurationItWasClonedFrom() {
        val clone = saved.configuration.clone() as TestoConfiguration

        assertSame(saved, settingsFor(liveProps(clone)))
    }

    fun testAReplayedRunOpensTheConfigurationItWasStartedWith() {
        assertSame(saved, settingsFor(replayedProps("Unit")))
    }

    fun testAReplayWhoseConfigurationIsGoneIsDisabled() {
        val props = replayedProps("Deleted since")

        assertNull(settingsFor(props))
        assertFalse(isEnabled(props))
    }
}
