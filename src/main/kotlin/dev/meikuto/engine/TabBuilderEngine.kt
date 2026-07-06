package dev.meikuto.engine

/**
 * Contrato de comunicación con el motor TabBuilder (bridge de Fase 2).
 *
 * El ViewModel y la UI dependen SOLO de esta interfaz — nunca de procesos,
 * rutas de Node ni parsing. En la Fase 4, TabBuilderEngine implementará estos
 * métodos lanzando `node src/bridge/main.js <cmd>` con GeneralCommandLine +
 * OSProcessHandler y convirtiendo cada línea NDJSON en un EngineEvent
 * mediante EngineEvent.parse().
 *
 * Todos los callbacks pueden invocarse desde hilos de fondo: quien consuma
 * los eventos es responsable de saltar al EDT si toca componentes Swing
 * (el ViewModel ya lo hace).
 */
interface EngineGateway {
    /** Pide los catálogos (`capabilities`) para poblar el formulario. */
    fun loadCapabilities(onEvent: (EngineEvent) -> Unit)

    /** Preflight (`check`) del combo framework/arquitectura seleccionado. */
    fun checkRequirements(
        frameworkId: String,
        architectureId: String?,
        requestId: String,
        onEvent: (EngineEvent) -> Unit,
    )
}

/**
 * Implementación de Fase 3: la conexión con Node está PROHIBIDA en esta fase
 * (reglas del plan), así que cada operación responde de inmediato con un
 * EngineEvent.Error explicativo. Esto permite ejercitar el ciclo completo
 * UI → ViewModel → Engine → eventos → UI sin lanzar ningún proceso.
 *
 * Fase 4 reemplaza ÚNICAMENTE los cuerpos de estos métodos (localización de
 * Node vía TabBuilderSettings/NodeLocator + OSProcessHandler). La firma, el
 * ViewModel y la UI no cambian.
 */
class TabBuilderEngine : EngineGateway {

    override fun loadCapabilities(onEvent: (EngineEvent) -> Unit) {
        onEvent(EngineEvent.Error(NOT_CONNECTED))
    }

    override fun checkRequirements(
        frameworkId: String,
        architectureId: String?,
        requestId: String,
        onEvent: (EngineEvent) -> Unit,
    ) {
        onEvent(EngineEvent.Error(NOT_CONNECTED))
    }

    private companion object {
        const val NOT_CONNECTED =
            "El motor Node aún no está conectado (se implementa en la Fase 4). " +
                "La interfaz ya está preparada para consumir sus eventos."
    }
}
