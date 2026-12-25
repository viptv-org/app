package org.viptv.app.updates

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val ROLLED_BACK_ENV = "VIPTV_UPDATE_ROLLED_BACK"
internal const val UPDATE_START_TIMEOUT_MILLIS = 120_000L

internal fun interface DesktopInstaller {
    suspend fun install(file: File, feed: UpdateFeed, progress: (Long) -> Unit, result: (InstallResult) -> Unit)
}

internal class DesktopInstallContext(
    val system: DesktopSystem,
    val host: DesktopUpdateHost,
    val files: UpdateStateStore,
    val scope: CoroutineScope,
    val installedVersionCode: Long,
    val installedVersionName: String,
) {
    fun markPending(feed: UpdateFeed) { files.pending = PendingUpdate(installedVersionCode, feed.versionCode, feed.versionName) }

    fun clearPending() {
        try { files.pending = null } catch (_: IOException) { }
    }

    fun exitThen(command: List<String>, onFailure: () -> Unit = {}) = scope.launch {
        try {
            host.prepareToExit()
            system.start(command)
            host.exit()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            onFailure()
        }
    }

    fun afterExit(vararg command: String): List<String> =
        listOf("/bin/sh", "-c", "while kill -0 ${system.pid} 2>/dev/null; do sleep 0.2; done; exec \"\$@\"", "viptv-relaunch") + command
}

internal fun desktopInstaller(install: DesktopInstall, context: DesktopInstallContext,
    startTimeoutMillis: Long = UPDATE_START_TIMEOUT_MILLIS): DesktopInstaller = when (install) {
    is DesktopInstall.LinuxArchive -> LinuxArchiveInstaller(install, context, startTimeoutMillis)
    is DesktopInstall.LinuxDeb -> LinuxDebInstaller(install, context)
    is DesktopInstall.WindowsMsi -> WindowsMsiInstaller(install, context)
    is DesktopInstall.MacDmg -> MacDmgInstaller(install, context)
}

internal class LinuxArchiveInstaller(
    private val install: DesktopInstall.LinuxArchive,
    private val context: DesktopInstallContext,
    private val startTimeoutMillis: Long,
) : DesktopInstaller {
    override suspend fun install(file: File, feed: UpdateFeed, progress: (Long) -> Unit, result: (InstallResult) -> Unit) {
        val target = install.versions.resolve(feed.versionCode.toString())
        val staging = install.versions.resolve(".${feed.versionCode}.part")
        withContext(Dispatchers.IO) {
            staging.toFile().deleteRecursively()
            Files.createDirectories(staging)
        }
        val code = try {
            context.system.run(listOf("tar", "-xzf", "-", "-C", staging.toString(), "--strip-components=1", "--no-same-owner"),
                input = file, inputProgress = progress)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { staging.toFile().deleteRecursively() }
            throw cancelled
        }
        withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                var moved = false
                try {
                    if (code != 0) throw IOException("tar exited with $code")
                    if (!isLaunchable(staging) || packagedVersionCode(staging) != feed.versionCode) {
                        throw UpdateVerificationException("The archive is not VIPTV ${feed.versionName}")
                    }
                    if (feed.versionCode != currentVersionCode(install)) target.toFile().deleteRecursively()
                    Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE)
                    moved = true
                    context.markPending(feed)
                    pointCurrentAt(install, feed.versionCode)
                } catch (error: Exception) {
                    staging.toFile().deleteRecursively()
                    if (moved) restoreArchive(feed)
                    throw error
                }
            }
            result(InstallResult.Success)
            context.scope.launch { handOff(feed, result) }
        }
    }

    private fun restoreArchive(feed: UpdateFeed) {
        try { pointCurrentAt(install, context.installedVersionCode) } catch (_: IOException) { }
        context.clearPending()
        if (currentVersionCode(install) != feed.versionCode) {
            install.versions.resolve(feed.versionCode.toString()).toFile().deleteRecursively()
        }
    }

    private suspend fun handOff(feed: UpdateFeed, result: (InstallResult) -> Unit) {
        val started = try {
            context.host.prepareToExit()
            context.system.start(listOf(install.launcher().toString()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (started == null) {
            withContext(NonCancellable + Dispatchers.IO) { restoreArchive(feed) }
            result(InstallResult.Failed)
            return
        }
        if (!awaitConfirmation(feed, started)) {
            started.destroy()
            withContext(NonCancellable + Dispatchers.IO) { restoreArchive(feed) }
            val restored = try {
                context.system.start(listOf(install.launcher().toString()),
                    mapOf(ROLLED_BACK_ENV to "${feed.versionCode}:${feed.versionName}"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (restored == null) {
                result(InstallResult.Failed)
                return
            }
        }
        context.host.exit()
    }

    private suspend fun awaitConfirmation(feed: UpdateFeed, started: DesktopProcess): Boolean {
        val deadline = System.nanoTime() + startTimeoutMillis * 1_000_000
        while (System.nanoTime() < deadline) {
            if (context.files.pending?.to != feed.versionCode) return true
            if (!started.alive) return context.files.pending?.to != feed.versionCode
            delay(200)
        }
        return false
    }
}

internal class LinuxDebInstaller(private val install: DesktopInstall.LinuxDeb, private val context: DesktopInstallContext) : DesktopInstaller {
    override suspend fun install(file: File, feed: UpdateFeed, progress: (Long) -> Unit, result: (InstallResult) -> Unit) {
        progress(feed.size)
        context.scope.launch {
            val code = try {
                context.markPending(feed)
                context.system.run(listOf("pkexec", "apt-get", "install", "-y", "--allow-downgrades", file.absolutePath))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                -1
            }
            when (code) {
                0 -> {
                    result(InstallResult.Success)
                    context.exitThen(context.afterExit(install.launcher.toString())) {
                        context.clearPending()
                        result(InstallResult.Failed)
                    }
                }
                PKEXEC_DISMISSED -> { context.clearPending(); result(InstallResult.Cancelled) }
                else -> { context.clearPending(); result(InstallResult.Failed) }
            }
        }
    }

    private companion object { const val PKEXEC_DISMISSED = 126 }
}

internal class WindowsMsiInstaller(private val install: DesktopInstall.WindowsMsi, private val context: DesktopInstallContext) : DesktopInstaller {
    override suspend fun install(file: File, feed: UpdateFeed, progress: (Long) -> Unit, result: (InstallResult) -> Unit) {
        progress(feed.size)
        context.markPending(feed)
        result(InstallResult.Success)
        context.exitThen(msiHandOffCommand(context.system.pid, file.absolutePath, install.executable.toString())) {
            context.clearPending()
            result(InstallResult.Failed)
        }
    }
}

internal fun powerShellQuote(value: String) = "'" + value.replace("'", "''") + "'"

internal fun msiHandOffScript(pid: Long, msi: String, executable: String): String =
    "Wait-Process -Id $pid -ErrorAction SilentlyContinue; " +
        "Start-Process -FilePath msiexec.exe -ArgumentList @('/i', ${powerShellQuote("\"$msi\"")}, '/passive', '/norestart') -Wait; " +
        "Start-Process -FilePath ${powerShellQuote(executable)}"

internal fun msiHandOffCommand(pid: Long, msi: String, executable: String): List<String> {
    val encoded = Base64.getEncoder().encodeToString(msiHandOffScript(pid, msi, executable).toByteArray(Charsets.UTF_16LE))
    return listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-EncodedCommand", encoded)
}

internal class MacDmgInstaller(private val install: DesktopInstall.MacDmg, private val context: DesktopInstallContext) : DesktopInstaller {
    override suspend fun install(file: File, feed: UpdateFeed, progress: (Long) -> Unit, result: (InstallResult) -> Unit) {
        if (!install.writable) {
            progress(feed.size)
            if (context.system.run(listOf("open", file.absolutePath)) != 0) throw IOException("open ${file.name} failed")
            context.markPending(feed)
            result(InstallResult.Success)
            return
        }
        val bundle = install.bundle
        val parent = bundle.parent
        val staged = parent.resolve(".${bundle.name}.new")
        val previous = parent.resolve(".${bundle.name}.old")
        val mount = withContext(Dispatchers.IO) { Files.createTempDirectory("viptv-update") }
        try {
            if (context.system.run(listOf("hdiutil", "attach", "-nobrowse", "-readonly", "-noautoopen", "-mountpoint", mount.toString(),
                    file.absolutePath)) != 0) throw IOException("hdiutil attach failed")
            progress(feed.size / 2)
            try {
                val app = withContext(Dispatchers.IO) { mount.listDirectoryEntries("*.app").firstOrNull() }
                    ?: throw UpdateVerificationException("The disk image has no app")
                withContext(Dispatchers.IO) { staged.toFile().deleteRecursively() }
                if (context.system.run(listOf("ditto", app.toString(), staged.toString())) != 0) throw IOException("ditto failed")
            } finally {
                context.system.run(listOf("hdiutil", "detach", mount.toString(), "-quiet"))
            }
            progress(feed.size)
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { swapBundle(bundle, staged, previous) }
                context.markPending(feed)
                result(InstallResult.Success)
                context.exitThen(context.afterExit("open", "-n", bundle.toString())) {
                    context.clearPending()
                    result(InstallResult.Failed)
                }
            }
        } catch (error: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { staged.toFile().deleteRecursively() }
            throw error
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { mount.toFile().delete() }
        }
    }
}

internal fun swapBundle(bundle: Path, staged: Path, previous: Path) {
    previous.toFile().deleteRecursively()
    Files.move(bundle, previous)
    try {
        Files.move(staged, bundle)
    } catch (error: Exception) {
        if (!bundle.exists()) Files.move(previous, bundle)
        throw error
    }
}
