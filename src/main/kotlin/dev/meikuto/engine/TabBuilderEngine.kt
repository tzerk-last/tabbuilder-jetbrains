package dev.meikuto.engine

import com.google.gson.Gson
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.SystemInfo
import dev.meikuto.settings.TabBuilderSettings
import java.io.File

/** Configuración que el ViewModel construye y el engine serializa a JSON para `create`. */
data class GenerationConfig(
    val projectName: String,
    val frameworkId: String,
    val templateId: String = "standard",
    val architectureId: String = "standard",
    val database: String = "none",
    val devops: String = "none",
    val targetFolder: String,
)

/**
 * Contrato de comunicación con el motor TabBuilder.
 *
 * El ViewModel y la UI dependen SOLO de esta interfaz. Todos los callbacks
 * pueden invocarse desde hilos de fondo: el ViewModel es responsable de
 * saltar al EDT antes de tocar componentes Swing.
 */
interface EngineGateway {
    fun loadCapabilities(onEvent: (EngineEvent) -> Unit)
    fun checkRequirements(
        frameworkId: String,
        architectureId: String?,
        requestId: String,
        onEvent: (EngineEvent) -> Unit,
    )
    fun generate(config: GenerationConfig, onEvent: (EngineEvent) -> Unit)
    fun respondRollback(confirm: Boolean)
}

// ─── Localizadores ───────────────────────────────────────────────────────────

object NodeLocator {
    fun find(): String? {
        val manual = TabBuilderSettings.instance.state.nodePath.trim()
        if (manual.isNotBlank() && File(manual).canExecute()) return manual

        val cmd = if (SystemInfo.isWindows) arrayOf("where", "node") else arrayOf("which", "node")
        try {
            val proc = Runtime.getRuntime().exec(cmd)
            val found = proc.inputStream.bufferedReader().readLine()?.trim()
            proc.waitFor()
            if (!found.isNullOrBlank() && File(found).canExecute()) return found
        } catch (_: Exception) {}

        val home = System.getProperty("user.home")
        val candidates = buildList {
            File("$home/.nvm/versions/node").listFiles()
                ?.sortedDescending()
                ?.forEach { add(File(it, "bin/node").absolutePath) }
            add("$home/.volta/bin/node")
            add("/usr/local/bin/node")
            add("/opt/homebrew/bin/node")
        }
        return candidates.firstOrNull { File(it).canExecute() }
    }
}

object EngineLocator {
    fun find(): File? {
        val manual = TabBuilderSettings.instance.state.enginePath.trim()
        if (manual.isNotBlank()) {
            val dir = File(manual)
            if (dir.isDirectory && dir.resolve("bridge/main.js").exists()) return dir
        }

        val plugin = PluginManagerCore.getPlugin(PluginId.getId("dev.meikuto.TabBuilder-jetbrains"))
        if (plugin != null) {
            val dir = plugin.pluginPath.resolve("engine").toFile()
            if (dir.isDirectory && dir.resolve("bridge/main.js").exists()) return dir
        }

        return null
    }
}

// ─── Implementación ──────────────────────────────────────────────────────────

class TabBuilderEngine(private val project: Project? = null) : EngineGateway {

    @Volatile private var rollbackProcess: Process? = null

    override fun loadCapabilities(onEvent: (EngineEvent) -> Unit) =
        runBridge(listOf("capabilities"), onEvent)

    override fun checkRequirements(
        frameworkId: String,
        architectureId: String?,
        requestId: String,
        onEvent: (EngineEvent) -> Unit,
    ) {
        val params = buildMap {
            put("frameworkId", frameworkId)
            if (architectureId != null) put("architectureId", architectureId)
            put("requestId", requestId)
        }
        runBridge(listOf("check", Gson().toJson(params)), onEvent)
    }

    override fun generate(config: GenerationConfig, onEvent: (EngineEvent) -> Unit) =
        runBridge(listOf("create", Gson().toJson(config)), onEvent, keepProcess = true)

    override fun respondRollback(confirm: Boolean) {
        val proc = rollbackProcess ?: return
        try {
            val answer = """{"command":"rollbackAnswer","confirm":$confirm}""" + "\n"
            proc.outputStream.write(answer.toByteArray())
            proc.outputStream.flush()
        } catch (_: Exception) {}
    }

    private fun runBridge(
        args: List<String>,
        onEvent: (EngineEvent) -> Unit,
        keepProcess: Boolean = false,
    ) {
        val node = NodeLocator.find() ?: run {
            notifyNodeNotFound()
            onEvent(EngineEvent.Error("Node.js no encontrado. Configura la ruta en Settings → Tools → TabBuilder."))
            return
        }
        val engineDir = EngineLocator.find() ?: run {
            onEvent(EngineEvent.Error("No se encontró engine/. Verifica la instalación del plugin."))
            return
        }

        val mainJs = engineDir.resolve("bridge/main.js").absolutePath
        ApplicationManager.getApplication().executeOnPooledThread {
            val cmd = GeneralCommandLine(buildList { add(node); add(mainJs); addAll(args) })
                .withWorkDirectory(engineDir)

            val handler = try {
                OSProcessHandler(cmd)
            } catch (e: ExecutionException) {
                onEvent(EngineEvent.Error("No se pudo lanzar el proceso: ${e.message}"))
                return@executeOnPooledThread
            }

            if (keepProcess) rollbackProcess = handler.process

            val buf = StringBuilder()
            handler.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    if (outputType != ProcessOutputTypes.STDOUT) return
                    buf.append(event.text)
                    var nl = buf.indexOf('\n')
                    while (nl >= 0) {
                        val line = buf.substring(0, nl)
                        buf.delete(0, nl + 1)
                        EngineEvent.parse(line)?.let(onEvent)
                        nl = buf.indexOf('\n')
                    }
                }
            })
            handler.startNotify()
            handler.waitFor()
            if (keepProcess) rollbackProcess = null
        }
    }

    private fun notifyNodeNotFound() {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("TabBuilder")
            .createNotification(
                "TabBuilder: Node.js no encontrado",
                "Configura la ruta en Settings → Tools → TabBuilder.",
                NotificationType.ERROR,
            )
            .notify(project)
    }
}
