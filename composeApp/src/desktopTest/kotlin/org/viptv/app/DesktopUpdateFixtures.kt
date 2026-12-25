package org.viptv.app

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import org.viptv.app.updates.*

internal class FakeDesktopProcess(var running: Boolean = true) : DesktopProcess {
    var destroyed = false
    override val alive get() = running
    override fun destroy() { destroyed = true; running = false }
}

internal class RecordingDesktopSystem(private val real: DesktopSystem? = null) : DesktopSystem {
    override val pid = 4242L
    val ran = RecordedList<List<String>>()
    val started = RecordedList<Pair<List<String>, Map<String, String>>>()
    var exitCodes: (List<String>) -> Int = { 0 }
    var startFailure: (List<String>) -> IOException? = { null }
    var onStart: (List<String>) -> FakeDesktopProcess = { FakeDesktopProcess() }
    var runGate: CompletableDeferred<Unit>? = null

    override suspend fun run(command: List<String>, input: File?, inputProgress: (Long) -> Unit): Int {
        ran += command
        runGate?.await()
        return real?.run(command, input, inputProgress) ?: exitCodes(command)
    }

    override fun start(command: List<String>, environment: Map<String, String>): DesktopProcess {
        started += command to environment
        startFailure(command)?.let { throw it }
        return onStart(command)
    }
}

internal class FailingUpdateStore(override val directory: File, var failWrites: Boolean = true, var failPending: Boolean = true) : UpdateStateStore {
    private val values = mutableMapOf<String, String>()
    private var pendingValue: PendingUpdate? = null

    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String?) {
        if (failWrites) throw IOException("No space left on device")
        if (value == null) values.remove(key) else values[key] = value
    }

    override var pending: PendingUpdate?
        get() = pendingValue
        set(value) {
            if (failPending && value != null) throw IOException("No space left on device")
            pendingValue = value
        }
}

internal class RecordingHost : DesktopUpdateHost {
    val events = RecordedList<String>()
    override suspend fun prepareToExit() { events += "prepare" }
    override fun exit() { events += "exit" }
}

internal fun fakeAppImage(parent: Path, versionCode: Long): Path {
    val image = parent.resolve(DESKTOP_PACKAGE_NAME)
    Files.createDirectories(image.resolve("bin"))
    Files.createDirectories(image.resolve("lib/app"))
    image.resolve(LINUX_LAUNCHER).toFile().apply { writeText("#!/bin/sh\necho $versionCode\n"); setExecutable(true) }
    image.resolve("lib/app/$DESKTOP_PACKAGE_NAME.cfg").toFile()
        .writeText("[JavaOptions]\njava-options=-Dviptv.version.code=$versionCode\njava-options=-Dviptv.version.name=0.1.$versionCode\n")
    return image
}

internal fun fakeAppArchive(directory: Path, versionCode: Long, packagedCode: Long = versionCode): File {
    val work = Files.createTempDirectory(directory, "image")
    fakeAppImage(work, packagedCode)
    val archive = directory.resolve("viptv-$versionCode.tar.gz").toFile()
    val code = ProcessBuilder("tar", "-czf", archive.absolutePath, "-C", work.toString(), DESKTOP_PACKAGE_NAME)
        .redirectErrorStream(true).start().waitFor()
    check(code == 0) { "tar failed" }
    return archive
}

internal fun installedArchiveLayout(root: Path, versionCode: Long): DesktopInstall.LinuxArchive {
    val version = root.resolve("versions/$versionCode")
    Files.createDirectories(version.parent)
    val image = fakeAppImage(Files.createTempDirectory(root, "seed"), versionCode)
    Files.move(image, version)
    Files.createSymbolicLink(root.resolve("current"), Path.of("versions", versionCode.toString()))
    return DesktopInstall.LinuxArchive(root, "x64")
}

internal fun desktopFeed(code: Long, archive: File, url: String, kind: String = "archive") =
    UpdateFeed(code, "0.1.$code", url, sha256(archive), archive.length(), kind = kind)

internal class LoopbackFeedServer(private val files: Map<String, () -> ByteArray>) : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val body = files[exchange.requestURI.path]?.invoke()
            if (body == null) exchange.sendResponseHeaders(404, -1)
            else { exchange.sendResponseHeaders(200, body.size.toLong()); exchange.responseBody.use { it.write(body) } }
            exchange.close()
        }
        start()
    }
    val origin = "http://127.0.0.1:${server.address.port}"
    override fun close() = server.stop(0)
}
