package dev.meikuto.viewmodel

import com.intellij.openapi.application.ApplicationManager
import dev.meikuto.engine.EngineEvent
import dev.meikuto.engine.EngineGateway
import dev.meikuto.engine.StepId
import dev.meikuto.engine.StepState
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * ViewModel de TabBuilder.
 *
 * Responsabilidades:
 *  - Único punto de mutación de TabBuilderState (update {} atómico).
 *  - Traducir interacciones de la UI en cambios de estado.
 *  - Delegar en EngineGateway y proyectar sus EngineEvent de vuelta al estado.
 *
 * Nunca toca Swing directamente: notifica a los suscriptores SIEMPRE en el
 * EDT (los eventos del motor llegarán desde hilos de proceso en Fase 4).
 * La dependencia fluye en un solo sentido: Form → ViewModel → Engine.
 */
class TabBuilderViewModel(private val engine: EngineGateway) {

    @Volatile
    private var state = TabBuilderState()

    private val listeners = CopyOnWriteArrayList<(TabBuilderState) -> Unit>()

    /** requestId del preflight vigente: respuestas obsoletas se descartan. */
    @Volatile
    private var activeCheckId: String? = null

    val current: TabBuilderState get() = state

    /** Suscribe y emite inmediatamente el estado actual (en el hilo llamante). */
    fun subscribe(listener: (TabBuilderState) -> Unit) {
        listeners += listener
        listener(state)
    }

    // ─── Mutaciones desde el formulario ──────────────────────────────────────

    fun onProjectNameChanged(value: String) = update { it.copy(projectName = value) }

    fun onFrameworkSelected(id: String?) = update { st ->
        // Cambiar de framework invalida la arquitectura y el preflight previos.
        val options = st.copy(framework = id).architectureOptions
        st.copy(
            framework = id,
            architecture = options.firstOrNull()?.id,
            requirements = emptyList(),
            requirementsOk = null,
        )
    }

    fun onArchitectureSelected(id: String?) = update {
        it.copy(architecture = id, requirements = emptyList(), requirementsOk = null)
    }

    fun onDatabaseSelected(id: String?) = update { it.copy(database = id) }

    fun onLocationChanged(value: String) = update { it.copy(location = value) }

    fun onDockerChanged(value: Boolean) = update { it.copy(docker = value) }

    fun onGithubActionsChanged(value: Boolean) = update { it.copy(githubActions = value) }

    fun clearErrors() = update { it.copy(errors = emptyList()) }

    // ─── Acciones que delegan en el motor ────────────────────────────────────

    /** Pide los catálogos al motor (Fase 3: responde error explicativo). */
    fun loadCapabilities() {
        update { it.copy(errors = emptyList()) }
        engine.loadCapabilities(::onEngineEvent)
    }

    /** Preflight del combo seleccionado. */
    fun checkRequirements() {
        val st = state
        val frameworkId = st.framework ?: return
        val requestId = UUID.randomUUID().toString()
        activeCheckId = requestId
        update { it.copy(checking = true, errors = emptyList(), requirementsOk = null) }
        engine.checkRequirements(frameworkId, st.architecture, requestId, ::onEngineEvent)
    }

    // ─── Proyección de eventos del motor sobre el estado ─────────────────────

    private fun onEngineEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.CapabilitiesLoaded -> update { st ->
                val caps = event.capabilities
                val fw = st.framework?.takeIf { id -> caps.frameworks.any { it.id == id } }
                st.copy(capabilities = caps, framework = fw)
            }

            is EngineEvent.RequirementsResult -> {
                // Descarta respuestas de un check superado por otro más reciente
                // (mismo criterio que el webview de VS Code con requestId).
                if (event.requestId != null && event.requestId != activeCheckId) return
                update {
                    it.copy(checking = false, requirements = event.tools, requirementsOk = event.ok)
                }
            }

            is EngineEvent.Step -> update {
                it.copy(progress = it.progress + (event.id to event.state))
            }

            is EngineEvent.Error -> update {
                it.copy(checking = false, generating = false, errors = it.errors + event.text)
            }

            is EngineEvent.Success -> update { st ->
                st.copy(generating = false, progress = st.progress + (StepId.VERIFY to StepState.DONE))
            }

            is EngineEvent.SuccessWithWarning -> update {
                it.copy(generating = false, errors = it.errors + event.warning)
            }

            // Ready / InstallStep / InstallLog / RollbackOffer / Unknown:
            // los consumirá GenerationPanel + consola en la Fase 4.
            else -> Unit
        }
    }

    // ─── Núcleo ──────────────────────────────────────────────────────────────

    private fun update(transform: (TabBuilderState) -> TabBuilderState) {
        synchronized(this) {
            state = transform(state)
        }
        notifyListeners()
    }

    private fun notifyListeners() {
        val snapshot = state
        val app = ApplicationManager.getApplication()
        if (app == null || app.isDispatchThread) {
            listeners.forEach { it(snapshot) }
        } else {
            app.invokeLater { listeners.forEach { it(snapshot) } }
        }
    }
}
