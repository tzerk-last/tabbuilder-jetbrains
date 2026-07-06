package dev.meikuto.toolwindow

import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import dev.meikuto.engine.TabBuilderEngine
import dev.meikuto.presentation.TabBuilderForm
import dev.meikuto.viewmodel.TabBuilderViewModel

/**
 * Punto de entrada del ToolWindow. SIN lógica (regla de Fase 3): compone
 * Engine → ViewModel → Form y entrega el componente al content manager.
 * DumbAware: la UI no depende de índices, puede abrirse durante el indexado.
 */
class TabBuilderToolWindowFactory : ToolWindowFactory, DumbAware {

    override fun shouldBeAvailable(project: Project) = true

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val viewModel = TabBuilderViewModel(TabBuilderEngine(project))
        val form = TabBuilderForm(project, viewModel, toolWindow.disposable)

        val content = ContentFactory.getInstance().createContent(form.component, "", false)
        toolWindow.contentManager.addContent(content)
        viewModel.loadCapabilities()
    }
}
