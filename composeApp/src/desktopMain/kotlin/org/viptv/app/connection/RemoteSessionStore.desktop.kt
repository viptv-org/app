package org.viptv.app.connection

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.viptv.app.desktopDataDirectory
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission

actual fun remoteSessionStore(): RemoteSessionStore = DesktopRemoteSessionStore()

private const val SESSION_LOCK_POLL_MILLIS = 10L

internal class DesktopRemoteSessionStore(
    private val delegate: RemoteSessionStore = NativeRemoteSessionStore(
        remembersNavigation = true,
        preferencesFactory = ::DesktopSessionPreferencesStore,
    ),
    private val lockPath: Path = desktopSessionLockPath(),
) : RemoteSessionStore by delegate {
    override suspend fun <T> withSessionLock(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use { channel ->
            var lock: FileLock? = null
            while (lock == null) {
                currentCoroutineContext().ensureActive()
                lock = channel.tryLock()
                if (lock == null) delay(SESSION_LOCK_POLL_MILLIS)
            }
            lock.use { currentCoroutineContext().ensureActive(); block() }
        }
    }
}

internal class DesktopSessionPreferencesStore(
    private val directory: Path = desktopSessionPreferencesDir(),
) : SessionPreferenceStore {
    override fun get(key: String): String? {
        val path = entryPath(key)
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null
        return Files.readString(path, Charsets.UTF_8)
    }

    override fun put(key: String, value: String) {
        val path = entryPath(key)
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory, "$key-", ".tmp")
        try {
            runCatching {
                Files.setPosixFilePermissions(temp, setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
            }
            Files.writeString(temp, value, Charsets.UTF_8)
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Exception) {
            runCatching { Files.deleteIfExists(temp) }
            throw error
        }
    }

    override fun remove(key: String) {
        Files.deleteIfExists(entryPath(key))
    }

    private fun entryPath(key: String): Path {
        require(key.isNotEmpty() && key.all { it.isLetterOrDigit() || it in "._-" }) { "Invalid preference key: $key" }
        return directory.resolve("$key.json")
    }
}

internal fun desktopSessionPreferencesDir(): Path =
    Paths.get(desktopDataDirectory(), "viptv-experiment", "session-state")

internal fun desktopSessionLockPath(): Path {
    val user = System.getProperty("user.name").map { if (it.isLetterOrDigit() || it in "._-") it else '_' }.joinToString("")
    return Paths.get(System.getProperty("java.io.tmpdir"), "viptv-$user-session.lock")
}
