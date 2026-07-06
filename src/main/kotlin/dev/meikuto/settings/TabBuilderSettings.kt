package dev.meikuto.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import javax.swing.JComponent

/**
 * Configuración persistente del plugin (nivel aplicación).
 *
 * Fase 3: solo se define el almacenamiento y su pantalla en Settings.
 * Fase 4: NodeLocator usará `nodePath` como override manual cuando la
 * detección automática (PATH, nvm, fnm, volta…) no encuentre Node, y
 * `enginePath` permitirá apuntar a un motor externo durante desarrollo
 * (por defecto se usará el empaquetado en resources del plugin).
 */
@Service(Service.Level.APP)
@State(name = "TabBuilderSettings", storages = [Storage("TabBuilderSettings.xml")])
class TabBuilderSettings : PersistentStateComponent<TabBuilderSettings.SettingsState> {

    class SettingsState {
        /** Ruta manual al ejecutable de Node. Vacío = detección automática (Fase 4). */
        var nodePath: String = ""

        /** Ruta manual al motor JS. Vacío = motor empaquetado en el plugin (Fase 4). */
        var enginePath: String = ""
    }

    private var state = SettingsState()

    override fun getState(): SettingsState = state

    override fun loadState(state: SettingsState) {
        this.state = state
    }

    companion object {
        val instance: TabBuilderSettings
            get() = service()
    }
}

/**
 * Pantalla en Settings → Tools → TabBuilder. Solo lee/escribe
 * TabBuilderSettings; no ejecuta ni valida Node (eso es Fase 4).
 */
class TabBuilderConfigurable : Configurable {

    private var nodeField: TextFieldWithBrowseButton? = null
    private var engineField: TextFieldWithBrowseButton? = null

    override fun getDisplayName(): String = "TabBuilder"

    override fun createComponent(): JComponent {
        val node = TextFieldWithBrowseButton()
        val engine = TextFieldWithBrowseButton()
        nodeField = node
        engineField = engine
        return panel {
            row("Ruta de Node.js:") {
                cell(node).align(AlignX.FILL)
                    .comment("Vacío = detección automática (PATH, nvm, fnm, volta). Se usa en la Fase 4.")
            }
            row("Ruta del motor:") {
                cell(engine).align(AlignX.FILL)
                    .comment("Vacío = motor empaquetado con el plugin. Útil para desarrollo del motor.")
            }
        }
    }

    override fun isModified(): Boolean {
        val s = TabBuilderSettings.instance.state
        return nodeField?.text != s.nodePath || engineField?.text != s.enginePath
    }

    override fun apply() {
        val s = TabBuilderSettings.instance.state
        s.nodePath = nodeField?.text.orEmpty()
        s.enginePath = engineField?.text.orEmpty()
    }

    override fun reset() {
        val s = TabBuilderSettings.instance.state
        nodeField?.text = s.nodePath
        engineField?.text = s.enginePath
    }

    override fun disposeUIResources() {
        nodeField = null
        engineField = null
    }
}
