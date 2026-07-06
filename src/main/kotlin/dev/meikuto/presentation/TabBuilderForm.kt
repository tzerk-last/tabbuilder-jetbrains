package dev.meikuto.presentation

import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import dev.meikuto.engine.Capabilities
import dev.meikuto.engine.CatalogOption
import dev.meikuto.engine.FrameworkInfo
import dev.meikuto.viewmodel.TabBuilderState
import dev.meikuto.viewmodel.TabBuilderViewModel
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.event.DocumentEvent

/**
 * Formulario principal de TabBuilder.
 *
 * Patrón: los componentes SOLO (a) reenvían interacciones al ViewModel y
 * (b) se re-renderizan desde TabBuilderState en render(). No hay estado
 * propio ni datos hardcodeados: los combos se pueblan exclusivamente desde
 * `state.capabilities` (comando `capabilities` del bridge, Fase 2).
 */
class TabBuilderForm(
    project: Project,
    private val viewModel: TabBuilderViewModel,
    parentDisposable: Disposable,
) {

    // ── Componentes (todos JetBrains) ────────────────────────────────────────

    private val projectNameField = JBTextField()

    private val frameworkModel = DefaultComboBoxModel<FrameworkInfo?>()
    private val frameworkCombo = ComboBox(frameworkModel).apply {
        renderer = Components.frameworkRenderer()
        isEnabled = false
    }

    private val architectureModel = DefaultComboBoxModel<CatalogOption?>()
    private val architectureCombo = ComboBox(architectureModel).apply {
        renderer = Components.catalogRenderer()
        isEnabled = false
    }

    private val databaseModel = DefaultComboBoxModel<CatalogOption?>()
    private val databaseCombo = ComboBox(databaseModel).apply {
        renderer = Components.catalogRenderer()
        isEnabled = false
    }

    private val locationField = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(
            project,
            FileChooserDescriptorFactory.createSingleFolderDescriptor()
                .withTitle("Selecciona la carpeta de destino"),
        )
    }

    private val dockerCheck = JBCheckBox("Docker")
    private val githubActionsCheck = JBCheckBox("GitHub Actions")

    private lateinit var validateButton: JButton
    private lateinit var generateButton: JButton

    private val errorLabel = Components.errorLabel()
    private val capabilitiesHint = Components.hint(
        "Los catálogos (frameworks, arquitecturas, bases de datos) se cargarán " +
            "del motor mediante el comando capabilities.",
    )

    private val generationPanel = GenerationPanel(project, parentDisposable)

    /** Capabilities ya volcadas a los combos (para no reconstruir modelos en cada render). */
    private var renderedCapabilities: Capabilities? = null

    /** true mientras render() escribe en los componentes: evita ecos al ViewModel. */
    private var rendering = false

    val component: JComponent = JBScrollPane(buildPanel()).apply {
        border = JBUI.Borders.empty()
    }

    init {
        wireListeners()
        viewModel.subscribe(::render)
        viewModel.addInstallLogListener { line ->
            generationPanel.console.print(line + "\n", ConsoleViewContentType.NORMAL_OUTPUT)
        }
    }

    // ── Layout (Kotlin UI DSL) ───────────────────────────────────────────────

    private fun buildPanel(): JComponent = panel {
        row { cell(Components.sectionTitle("Proyecto")) }
        row("Nombre:") { cell(projectNameField).align(AlignX.FILL) }
        row("Framework:") { cell(frameworkCombo).align(AlignX.FILL) }
        row("Arquitectura:") { cell(architectureCombo).align(AlignX.FILL) }
        row("Base de datos:") { cell(databaseCombo).align(AlignX.FILL) }
        row("Ruta destino:") { cell(locationField).align(AlignX.FILL) }

        row { cell(Components.sectionTitle("DevOps")) }
        row {
            cell(dockerCheck)
            cell(githubActionsCheck)
        }

        row {
            button("Validar requisitos") { viewModel.checkRequirements() }
                .applyToComponent { validateButton = this }
            button("Generar") { viewModel.generate() }
                .applyToComponent {
                    generateButton = this
                    isEnabled = false
                }
        }

        row { cell(capabilitiesHint) }
        row { cell(errorLabel).align(AlignX.FILL) }
        row { cell(generationPanel.component).align(AlignX.FILL) }
    }.apply {
        border = JBUI.Borders.empty(10)
    }

    // ── UI → ViewModel ───────────────────────────────────────────────────────

    private fun wireListeners() {
        projectNameField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                if (!rendering) viewModel.onProjectNameChanged(projectNameField.text)
            }
        })

        locationField.textField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                if (!rendering) viewModel.onLocationChanged(locationField.text)
            }
        })

        frameworkCombo.addActionListener {
            if (!rendering) viewModel.onFrameworkSelected((frameworkCombo.selectedItem as? FrameworkInfo)?.id)
        }
        architectureCombo.addActionListener {
            if (!rendering) viewModel.onArchitectureSelected((architectureCombo.selectedItem as? CatalogOption)?.id)
        }
        databaseCombo.addActionListener {
            if (!rendering) viewModel.onDatabaseSelected((databaseCombo.selectedItem as? CatalogOption)?.id)
        }

        dockerCheck.addItemListener {
            if (!rendering) viewModel.onDockerChanged(dockerCheck.isSelected)
        }
        githubActionsCheck.addItemListener {
            if (!rendering) viewModel.onGithubActionsChanged(githubActionsCheck.isSelected)
        }
    }

    // ── Estado → UI ──────────────────────────────────────────────────────────

    private fun render(state: TabBuilderState) {
        rendering = true
        try {
            renderCapabilities(state)
            renderSelections(state)
            renderFlags(state)
            renderErrors(state)
            generationPanel.render(state)
        } finally {
            rendering = false
        }
    }

    /** Vuelca los catálogos a los combos SOLO cuando capabilities cambia. */
    private fun renderCapabilities(state: TabBuilderState) {
        val caps = state.capabilities
        if (caps === renderedCapabilities) return
        renderedCapabilities = caps

        frameworkModel.removeAllElements()
        databaseModel.removeAllElements()

        if (caps != null) {
            // Frameworks agrupados siguiendo el orden de categorías del motor.
            val byId = caps.frameworks.filter { it.enabled }.associateBy { it.id }
            val ordered = caps.categories.flatMap { cat -> cat.frameworks.mapNotNull { byId[it] } }
            val rest = byId.values.filterNot { fw -> ordered.any { it.id == fw.id } }
            (ordered + rest).forEach(frameworkModel::addElement)

            caps.databases.forEach(databaseModel::addElement)
            capabilitiesHint.isVisible = false
        } else {
            capabilitiesHint.isVisible = true
        }

        frameworkCombo.isEnabled = caps != null
        databaseCombo.isEnabled = caps != null
    }

    private fun renderSelections(state: TabBuilderState) {
        if (projectNameField.text != state.projectName) projectNameField.text = state.projectName
        if (locationField.text != state.location) locationField.text = state.location

        selectById(frameworkCombo, state.framework) { it?.id }

        // Las opciones de arquitectura dependen del framework: reconstruir si difieren.
        val options = state.architectureOptions
        val currentIds = (0 until architectureModel.size).mapNotNull { architectureModel.getElementAt(it)?.id }
        if (currentIds != options.map { it.id }) {
            architectureModel.removeAllElements()
            options.forEach(architectureModel::addElement)
        }
        architectureCombo.isEnabled = options.isNotEmpty()
        selectById(architectureCombo, state.architecture) { it?.id }

        selectById(databaseCombo, state.database) { it?.id }

        if (dockerCheck.isSelected != state.docker) dockerCheck.isSelected = state.docker
        if (githubActionsCheck.isSelected != state.githubActions) githubActionsCheck.isSelected = state.githubActions
    }

    private fun renderFlags(state: TabBuilderState) {
        if (::validateButton.isInitialized) {
            validateButton.isEnabled = state.canValidate
            validateButton.text = if (state.checking) "Validando…" else "Validar requisitos"
        }
        if (::generateButton.isInitialized) {
            generateButton.isEnabled = state.canGenerate
        }
    }

    private fun renderErrors(state: TabBuilderState) {
        if (state.errors.isEmpty()) {
            errorLabel.isVisible = false
            errorLabel.text = ""
        } else {
            errorLabel.text = "<html>${state.errors.joinToString("<br>")}</html>"
            errorLabel.isVisible = true
        }
    }

    private fun <T> selectById(combo: ComboBox<T>, id: String?, idOf: (T?) -> String?) {
        val model = combo.model
        for (i in 0 until model.size) {
            val item = model.getElementAt(i)
            if (idOf(item) == id) {
                if (combo.selectedIndex != i) combo.selectedIndex = i
                return
            }
        }
        if (id == null && combo.selectedIndex != -1 && model.size == 0) combo.selectedIndex = -1
    }
}
