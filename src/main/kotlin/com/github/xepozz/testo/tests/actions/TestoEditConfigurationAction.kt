package com.github.xepozz.testo.tests.actions

import com.github.xepozz.testo.TestoBundle
import com.github.xepozz.testo.tests.TestoConsoleProperties
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.impl.EditConfigurationsDialog
import com.intellij.execution.impl.ProjectRunConfigurationConfigurable
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction

/**
 * *Edit Configuration…* in the test results' ⋮ menu: the Run/Debug Configurations dialog, opened on the configuration
 * the run on screen was started with. Disabled once no saved configuration matches it.
 */
class TestoEditConfigurationAction(
    private val props: TestoConsoleProperties,
) : DumbAwareAction(
    TestoBundle.messagePointer("testo.run.edit.configuration"),
    TestoBundle.messagePointer("testo.run.edit.configuration.description"),
    AllIcons.Actions.EditSource,
) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = settings() != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val settings = settings() ?: return
        val configurable = object : ProjectRunConfigurationConfigurable(props.project) {
            override fun getInitialSelectedConfiguration(): RunnerAndConfigurationSettings = settings
        }
        EditConfigurationsDialog(props.project, configurable, e.dataContext).show()
    }

    private fun settings(): RunnerAndConfigurationSettings? =
        props.runConfiguration()?.let { RunManager.getInstance(props.project).settingsOf(it) }
}

/**
 * The saved settings [configuration] stands for. A *Rerun Failed Tests* clone or a replay's restored configuration is
 * a copy, never the saved instance, so it is matched by type and name.
 */
internal fun RunManager.settingsOf(configuration: RunConfiguration): RunnerAndConfigurationSettings? =
    findSettings(configuration) ?: findConfigurationByTypeAndName(configuration.type, configuration.name)
