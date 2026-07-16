package dev.meikuto.presentation

import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.icons.AllIcons
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import dev.meikuto.engine.StepId
import dev.meikuto.engine.StepState
import dev.meikuto.viewmodel.TabBuilderState
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.SwingConstants
import javax.swing.JPanel

/**
 * Sección de progreso del pipeline + consola de salida del proceso.
 *
 * Fase 3: los cuatro pasos se renderizan desde `state.progress` (el mapa que
 * el ViewModel ya actualiza al recibir EngineEvent.Step) y la ConsoleView
 * queda creada, colapsada y SIN conexión — en Fase 4 los eventos
 * InstallLog/InstallStep del motor se imprimirán aquí.
 *
 * Sin lógica: 100% render de estado.
 */
class GenerationPanel(project: Project, parentDisposable: Disposable) {

    private val stepLabels: Map<StepId, JBLabel> = StepId.entries.associateWith { step ->
        JBLabel(step.label, Components.stepIcon(StepState.PENDING), SwingConstants.LEADING).apply {
            border = JBUI.Borders.empty(3, 8)
        }
    }

    /**
     * ConsoleView de la plataforma, preparada para la Fase 4. Se registra en
     * el Disposable del ToolWindow: la plataforma la libera al cerrar.
     */
    val console: ConsoleView = TextConsoleBuilderFactory.getInstance()
        .createBuilder(project)
        .console
        .also { Disposer.register(parentDisposable, it) }

    val component: JComponent = buildPanel()

    private fun buildPanel(): JComponent {
        val root = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            border = JBUI.Borders.emptyTop(8)
        }

        // ── Pasos del pipeline ───────────────────────────────────────────────
        val steps = JBPanel<JBPanel<*>>().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            StepId.entries.forEach { add(stepLabels.getValue(it)) }
        }

        val progressSection = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(Components.sectionTitle("Progreso"), BorderLayout.NORTH)
            add(steps, BorderLayout.CENTER)
        }

        // ── Consola colapsable ───────────────────────────────────────────────
        val consoleHost = JPanel(BorderLayout()).apply {
            preferredSize = Dimension(0, JBUI.scale(180))
            add(console.component, BorderLayout.CENTER)
        }
        var consoleExpanded = false
        val headerLabel = JBLabel("Salida del proceso", AllIcons.General.ArrowRight, SwingConstants.LEFT).apply {
            font = JBFont.label().asBold()
            border = JBUI.Borders.empty(4, 0)
            cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
        }
        consoleHost.isVisible = false
        headerLabel.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                consoleExpanded = !consoleExpanded
                consoleHost.isVisible = consoleExpanded
                headerLabel.icon = if (consoleExpanded) AllIcons.General.ArrowDown else AllIcons.General.ArrowRight
                consoleHost.parent?.revalidate()
            }
        })
        val decoratorHost = JBPanel<JBPanel<*>>(BorderLayout()).apply {
            add(headerLabel, BorderLayout.NORTH)
            add(consoleHost, BorderLayout.CENTER)
        }

        root.add(progressSection, BorderLayout.NORTH)
        root.add(decoratorHost, BorderLayout.CENTER)
        return root
    }

    /** Re-render de los pasos a partir del estado central. */
    fun render(state: TabBuilderState) {
        state.progress.forEach { (step, stepState) ->
            stepLabels.getValue(step).icon = Components.stepIcon(stepState)
        }
    }
}
