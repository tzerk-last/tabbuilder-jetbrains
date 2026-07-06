package dev.meikuto.viewmodel

import dev.meikuto.engine.Capabilities
import dev.meikuto.engine.CatalogOption
import dev.meikuto.engine.StepId
import dev.meikuto.engine.StepState
import dev.meikuto.engine.ToolInfo

/**
 * Estado central e INMUTABLE de la interfaz. Cada interacción produce una
 * copia nueva vía ViewModel.update {} y toda la UI se re-renderiza a partir
 * de él — un único flujo de datos, sin estado suelto en los componentes.
 *
 * `capabilities` empieza en null: los combos permanecen vacíos/deshabilitados
 * hasta que el motor los provea (regla de Fase 3: nada hardcodeado).
 */
data class TabBuilderState(
    // ── Selecciones del formulario ───────────────────────────────────────────
    val projectName: String = "",
    val framework: String? = null,      // id de FrameworkInfo
    val architecture: String? = null,   // id de CatalogOption (tipo de proyecto)
    val database: String? = null,       // id de CatalogOption
    val location: String = "",
    val docker: Boolean = false,
    val githubActions: Boolean = false,

    // ── Flags de proceso ─────────────────────────────────────────────────────
    val checking: Boolean = false,
    val generating: Boolean = false,

    // ── Datos provistos por el motor ─────────────────────────────────────────
    val capabilities: Capabilities? = null,
    val requirements: List<ToolInfo> = emptyList(),
    val requirementsOk: Boolean? = null, // null = aún sin comprobar

    // ── Progreso del pipeline ────────────────────────────────────────────────
    val progress: Map<StepId, StepState> = StepId.entries.associateWith { StepState.PENDING },

    // ── Errores user-facing ──────────────────────────────────────────────────
    val errors: List<String> = emptyList(),
) {
    /** Tipos de proyecto aplicables al framework seleccionado. */
    val architectureOptions: List<CatalogOption>
        get() = capabilities?.projectTypesFor(framework) ?: emptyList()

    /** El formulario tiene lo mínimo para un preflight. */
    val canValidate: Boolean
        get() = framework != null && !checking && !generating

    /**
     * Fase 3: SIEMPRE false — el botón Generar queda deshabilitado por regla
     * del plan. Fase 4 lo derivará de (formulario completo && !generating).
     */
    val canGenerate: Boolean
        get() = false
}
