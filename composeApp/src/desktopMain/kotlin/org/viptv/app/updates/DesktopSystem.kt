package org.viptv.app.updates

import java.io.File
import java.io.IOException
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal interface DesktopProcess {
    val alive: Boolean
    fun destroy()
}

internal interface DesktopSystem {
    val pid: Long
    suspend fun run(command: List<String>, input: File? = null, inputProgress: (Long) -> Unit = {}): Int
    fun start(command: List<String>, environment: Map<String, String> = emptyMap()): DesktopProcess
}

internal interface DesktopUpdateHost {
    suspend fun prepareToExit()
    fun exit()
}

// A jpackage launcher that inherits _JPACKAGE_LAUNCHER ignores its own .cfg and starts a bare java, and one that
// inherits this launcher's LD_LIBRARY_PATH loads this build's lib/app ahead of its own.
internal fun childEnvironment(environment: MutableMap<String, String>, extra: Map<String, String> = emptyMap(),
    appLibraries: String? = runningAppLibraries()) {
    environment.keys.removeAll { it.startsWith("_JPACKAGE") }
    val libraryPath = environment["LD_LIBRARY_PATH"]
    if (appLibraries != null && libraryPath != null) {
        val kept = libraryPath.split(':').filter { it.isNotEmpty() && it != appLibraries }
        if (kept.isEmpty()) environment.remove("LD_LIBRARY_PATH") else environment["LD_LIBRARY_PATH"] = kept.joinToString(":")
    }
    environment.putAll(extra)
}

internal fun runningAppLibraries(appPath: String? = System.getProperty("jpackage.app-path")): String? =
    appPath?.let { File(it).absoluteFile.parentFile?.parentFile?.resolve("lib")?.resolve("app")?.path }

internal class JvmDesktopSystem(private val log: File) : DesktopSystem {
    override val pid: Long get() = ProcessHandle.current().pid()

    override suspend fun run(command: List<String>, input: File?, inputProgress: (Long) -> Unit): Int = withContext(Dispatchers.IO) {
        log.parentFile?.mkdirs()
        val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        childEnvironment(builder.environment())
        val process = builder.start()
        try {
            process.outputStream.use { stdin ->
                if (input != null) input.inputStream().use { source ->
                    val buffer = ByteArray(256 * 1024)
                    var sent = 0L
                    try {
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            stdin.write(buffer, 0, count)
                            sent += count
                            inputProgress(sent)
                        }
                    } catch (_: IOException) {
                    }
                }
            }
            runInterruptible { process.waitFor() }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    override fun start(command: List<String>, environment: Map<String, String>): DesktopProcess {
        log.parentFile?.mkdirs()
        val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log))
            .redirectInput(ProcessBuilder.Redirect.from(File(if (desktopOs() == DesktopOs.Windows) "NUL" else "/dev/null")))
        childEnvironment(builder.environment(), environment)
        val process = builder.start()
        return object : DesktopProcess {
            override val alive get() = process.isAlive
            override fun destroy() { process.destroy() }
        }
    }
}

internal data class PendingUpdate(val from: Long, val to: Long, val toName: String)

internal interface UpdateStateStore {
    val directory: File
    fun read(key: String): String?
    fun write(key: String, value: String?)
    var pending: PendingUpdate?
}

internal class DesktopUpdateFiles(override val directory: File) : UpdateStateStore {
    private val stateFile = File(directory, "update-state.properties")
    private val pendingFile = File(directory, "update-pending.properties")

    override fun read(key: String): String? = load(stateFile).getProperty(key)

    @Synchronized
    override fun write(key: String, value: String?) {
        val properties = load(stateFile)
        if (value == null) properties.remove(key) else properties.setProperty(key, value)
        store(stateFile, properties)
    }

    override var pending: PendingUpdate?
        get() {
            if (!pendingFile.isFile) return null
            val properties = load(pendingFile)
            val from = properties.getProperty("from")?.toLongOrNull() ?: return null
            val to = properties.getProperty("to")?.toLongOrNull() ?: return null
            return PendingUpdate(from, to, properties.getProperty("to_name").orEmpty())
        }
        set(value) {
            if (value == null) { pendingFile.delete(); return }
            store(pendingFile, Properties().apply {
                setProperty("from", value.from.toString()); setProperty("to", value.to.toString()); setProperty("to_name", value.toName)
            })
        }

    private fun load(file: File) = Properties().apply { if (file.isFile) runCatching { file.inputStream().use(::load) } }

    private fun store(file: File, properties: Properties) {
        directory.mkdirs()
        val temporary = File(directory, file.name + ".tmp")
        try {
            temporary.outputStream().use { output -> properties.store(output, null); output.fd.sync() }
            java.nio.file.Files.move(temporary.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }
}
