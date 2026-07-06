package dev.meikuto.engine

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Espejo Kotlin del protocolo definido en el motor (src/shared/protocol.js,
 * Fase 2). Fuente única del lado JVM: nombres de comando, ids de paso y
 * estados. NO duplica lógica del motor — solo la FORMA de los mensajes.
 *
 * Cada línea que el bridge emite por stdout es un JSON con al menos:
 *   { "protocol": 1, "command": "<OUT.*>", ...payload }
 */
object EngineProtocol {
    /** Versión soportada por esta UI. Debe coincidir con PROTOCOL_VERSION del motor. */
    const val VERSION = 1

    // Comandos OUT (motor → interfaz) — literales idénticos a protocol.js
    const val READY = "ready"
    const val STEP = "step"
    const val INSTALL_STEP = "installStep"
    const val INSTALL_LOG = "installLog"
    const val ERROR = "error"
    const val SUCCESS = "success"
    const val SUCCESS_WITH_WARNING = "successWithWarning"
    const val REQUIREMENTS_RESULT = "requirementsResult"
    const val CAPABILITIES = "capabilities"
    const val ROLLBACK_OFFER = "rollbackOffer"

    // Comandos IN (interfaz → motor)
    const val CMD_CAPABILITIES = "capabilities"
    const val CMD_CHECK = "check"
    const val CMD_CREATE = "create"
    const val CMD_ROLLBACK_ANSWER = "rollbackAnswer"
}

/** Ids de paso del pipeline, en el orden en que se muestran. */
enum class StepId(val wire: String, val label: String) {
    STRUCTURE("structure", "Structure"),
    DEVOPS("devops", "DevOps"),
    INSTALL("install", "Install"),
    VERIFY("verify", "Verify");

    companion object {
        fun fromWire(wire: String?): StepId? = entries.firstOrNull { it.wire == wire }
    }
}

/** Estados posibles de un paso (PENDING es local: aún sin evento). */
enum class StepState(val wire: String) {
    PENDING(""),
    RUNNING("running"),
    DONE("done"),
    WARN("warn"),
    ERROR("error"),
    SKIP("skip");

    companion object {
        fun fromWire(wire: String?): StepState = entries.firstOrNull { it.wire == wire } ?: PENDING
    }
}

// ─── Capabilities (catálogos del motor) ──────────────────────────────────────

data class EngineInfo(val name: String = "", val version: String = "")

data class FrameworkInfo(
    val id: String = "",
    val name: String = "",
    val icon: String = "",
    val lang: String = "",
    val description: String = "",
    val version: String? = null,
    val port: Int? = null,
    val enabled: Boolean = true,
)

data class CategoryInfo(
    val id: String = "",
    val label: String = "",
    val frameworks: List<String> = emptyList(),
)

/** Entrada genérica de catálogo (tipos de proyecto, bases de datos, devops). */
data class CatalogOption(
    val id: String = "",
    val name: String = "",
    val icon: String = "",
    val desc: String = "",
) {
    override fun toString(): String = name
}

/** Herramienta reportada por el preflight (requirementsResult). */
data class ToolInfo(
    val id: String = "",
    val name: String = "",
    val available: Boolean = false,
    val version: String? = null,
    val installHint: String? = null,
)

/**
 * Payload del mensaje `capabilities` del bridge. La UI se puebla EXCLUSIVAMENTE
 * desde este objeto (regla de Fase 3: nada hardcodeado).
 */
data class Capabilities(
    val protocol: Int = 0,
    val engine: EngineInfo = EngineInfo(),
    val frameworks: List<FrameworkInfo> = emptyList(),
    val categories: List<CategoryInfo> = emptyList(),
    val projectTypes: List<CatalogOption> = emptyList(),
    val frameworkProjectTypes: Map<String, List<String>> = emptyMap(),
    val databases: List<CatalogOption> = emptyList(),
    val devops: List<CatalogOption> = emptyList(),
) {
    /** Tipos de proyecto aplicables a un framework, resueltos contra el catálogo. */
    fun projectTypesFor(frameworkId: String?): List<CatalogOption> {
        if (frameworkId == null) return emptyList()
        val ids = frameworkProjectTypes[frameworkId] ?: listOf("standard")
        val byId = projectTypes.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }
}

// ─── Eventos ─────────────────────────────────────────────────────────────────

/**
 * Evento tipado emitido por el motor. `EngineEvent.parse(line)` convierte una
 * línea NDJSON del bridge en su tipo Kotlin (Fase 4 conectará el proceso real;
 * el parser se define ya para que la UI se diseñe contra el protocolo).
 */
sealed interface EngineEvent {
    data class Ready(val engine: String, val pid: Int?) : EngineEvent
    data class Step(val id: StepId, val label: String?, val state: StepState) : EngineEvent
    data class InstallStep(val label: String, val detail: String) : EngineEvent
    data class InstallLog(val line: String) : EngineEvent
    data class Error(val text: String) : EngineEvent
    data class Success(val path: String) : EngineEvent
    data class SuccessWithWarning(val path: String, val warning: String, val manualCmd: String) : EngineEvent
    data class RequirementsResult(
        val requestId: String?,
        val ok: Boolean,
        val tools: List<ToolInfo>,
    ) : EngineEvent
    data class CapabilitiesLoaded(val capabilities: Capabilities) : EngineEvent
    data class RollbackOffer(val path: String) : EngineEvent
    /** Comando desconocido o versión de protocolo futura: se conserva crudo. */
    data class Unknown(val raw: String) : EngineEvent

    companion object {
        private val gson = Gson()

        /**
         * Parsea una línea NDJSON del bridge. Devuelve null para líneas vacías
         * o no-JSON (el bridge garantiza stdout puro, pero la UI es defensiva).
         */
        @JvmStatic
        fun parse(line: String): EngineEvent? {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return null
            val obj: JsonObject = try {
                JsonParser.parseString(trimmed).asJsonObject
            } catch (_: Exception) {
                return null
            }
            return fromJson(obj, trimmed)
        }

        private fun JsonObject.str(key: String): String? =
            if (has(key) && get(key).isJsonPrimitive) get(key).asString else null

        private fun fromJson(o: JsonObject, raw: String): EngineEvent = when (o.str("command")) {
            EngineProtocol.READY -> Ready(
                engine = o.str("engine") ?: "",
                pid = if (o.has("pid")) o.get("pid").asInt else null,
            )
            EngineProtocol.STEP -> {
                val id = StepId.fromWire(o.str("id"))
                if (id == null) Unknown(raw)
                else Step(id, o.str("label"), StepState.fromWire(o.str("state")))
            }
            EngineProtocol.INSTALL_STEP -> InstallStep(o.str("label") ?: "", o.str("detail") ?: "")
            EngineProtocol.INSTALL_LOG -> InstallLog(o.str("line") ?: "")
            EngineProtocol.ERROR -> Error(o.str("text") ?: "Error desconocido del motor.")
            EngineProtocol.SUCCESS -> Success(o.str("path") ?: "")
            EngineProtocol.SUCCESS_WITH_WARNING -> SuccessWithWarning(
                path = o.str("path") ?: "",
                warning = o.str("warning") ?: "",
                manualCmd = o.str("manualCmd") ?: "",
            )
            EngineProtocol.REQUIREMENTS_RESULT -> {
                val tools = o.getAsJsonObject("environment")
                    ?.getAsJsonArray("tools")
                    ?.map { gson.fromJson(it, ToolInfo::class.java) }
                    ?: emptyList()
                RequirementsResult(o.str("requestId"), o.get("ok")?.asBoolean == true, tools)
            }
            EngineProtocol.CAPABILITIES -> CapabilitiesLoaded(gson.fromJson(o, Capabilities::class.java))
            EngineProtocol.ROLLBACK_OFFER -> RollbackOffer(o.str("path") ?: "")
            else -> Unknown(raw)
        }
    }
}
