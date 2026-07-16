package dev.meikuto.toolwindow

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowAnchor
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import dev.meikuto.engine.TabBuilderEngine
import dev.meikuto.presentation.TabBuilderForm
import dev.meikuto.viewmodel.TabBuilderViewModel
import javax.swing.Icon

class TabBuilderToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun shouldBeAvailable(project: Project) = true

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val viewModel = TabBuilderViewModel(TabBuilderEngine(project))
        val form = TabBuilderForm(project, viewModel, toolWindow.disposable)

        val content = ContentFactory.getInstance().createContent(form.component, "", false)
        toolWindow.contentManager.addContent(content)
        viewModel.loadCapabilities()
    }

    // Explicit overrides prevent the Kotlin compiler from generating ACC_BRIDGE methods
    // that delegate to the deprecated/experimental ToolWindowFactory default implementations.

    @Suppress("OVERRIDE_DEPRECATION")
    override fun isApplicable(project: Project): Boolean = shouldBeAvailable(project)

    @Suppress("OVERRIDE_DEPRECATION")
    override val isDoNotActivateOnStart: Boolean = false

    @Suppress("UnstableApiUsage")
    override suspend fun manage(toolWindow: ToolWindow, toolWindowManager: ToolWindowManager) {}

    @Suppress("UnstableApiUsage")
    override val anchor: ToolWindowAnchor? = null

    @Suppress("UnstableApiUsage")
    override val icon: Icon? = null
}
