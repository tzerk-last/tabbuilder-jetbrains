package dev.meikuto.presentation

import com.intellij.icons.AllIcons
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import dev.meikuto.engine.CatalogOption
import dev.meikuto.engine.FrameworkInfo
import dev.meikuto.engine.StepState
import javax.swing.Icon
import javax.swing.ListCellRenderer

/**
 * Piezas visuales compartidas por el formulario y el panel de generación.
 * Regla de theming: cero colores fijos — solo iconos de plataforma (theme-aware
 * por diseño), JBFont y foregrounds de UIUtil, de modo que Light/Dark/High
 * Contrast funcionan sin código adicional.
 */
object Components {

    /** Título de sección (mismo estilo en todo el panel). */
    fun sectionTitle(text: String): JBLabel = JBLabel(text).apply {
        font = JBFont.label().asBold()
        border = JBUI.Borders.empty(8, 0, 4, 0)
    }

    /** Texto secundario/apagado (usa el foreground contextual del LaF). */
    fun hint(text: String): JBLabel = JBLabel(text).apply {
        foreground = UIUtil.getContextHelpForeground()
        font = JBFont.small()
    }

    /** Label para errores user-facing (foreground de error del LaF). */
    fun errorLabel(): JBLabel = JBLabel().apply {
        foreground = UIUtil.getErrorForeground()
        border = JBUI.Borders.emptyTop(4)
        isVisible = false
    }

    /**
     * Icono de estado de un paso del pipeline. Iconos estándar de la
     * plataforma: consistentes con el resto del IDE y adaptados al tema.
     */
    fun stepIcon(state: StepState): Icon = when (state) {
        StepState.PENDING -> AllIcons.RunConfigurations.TestNotRan
        StepState.RUNNING -> AnimatedIcon.Default()
        StepState.DONE -> AllIcons.General.InspectionsOK
        StepState.WARN -> AllIcons.General.Warning
        StepState.ERROR -> AllIcons.General.Error
        StepState.SKIP -> AllIcons.RunConfigurations.TestSkipped
    }

    /** Renderer de frameworks: "Nombre (lang)" con placeholder para null. */
    fun frameworkRenderer(): ListCellRenderer<in FrameworkInfo?> =
        object : SimpleListCellRenderer<FrameworkInfo?>() {
            override fun customize(
                list: javax.swing.JList<out FrameworkInfo?>,
                value: FrameworkInfo?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean,
            ) {
                text = value?.let { "${it.name} (${it.lang})" } ?: PLACEHOLDER
            }
        }

    /** Renderer genérico de catálogo con placeholder para null. */
    fun catalogRenderer(): ListCellRenderer<in CatalogOption?> =
        object : SimpleListCellRenderer<CatalogOption?>() {
            override fun customize(
                list: javax.swing.JList<out CatalogOption?>,
                value: CatalogOption?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean,
            ) {
                text = value?.name ?: PLACEHOLDER
            }
        }

    /** Texto mostrado cuando el combo aún no tiene datos del motor. */
    const val PLACEHOLDER = "— esperando capabilities del motor —"
}
