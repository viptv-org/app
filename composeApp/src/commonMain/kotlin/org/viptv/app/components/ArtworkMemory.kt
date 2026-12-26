package org.viptv.app.components

import coil3.network.HttpException
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.viptv.app.connection.isFinalRefusal
import org.viptv.engine.wire.Card
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val ARTWORK_MEMORY_LIMIT = 512
internal val showKinds = setOf("series", "anime")
internal val GONE_ARTWORK_LIFETIME = 1.hours

// One 404 is one request until the lifetime ends; a picture can be added upstream later, so the answer is not kept for good.
internal class GoneArtworkMemory(private val time: TimeSource = TimeSource.Monotonic) {
    private val lock = SynchronizedObject()
    private val gone = LinkedHashMap<String, TimeMark>()

    fun contains(url: String?): Boolean = synchronized(lock) {
        val since = gone[url ?: return@synchronized false] ?: return@synchronized false
        (since.elapsedNow() < GONE_ARTWORK_LIFETIME).also { if (!it) gone.remove(url) }
    }

    fun record(url: String?) {
        if (url == null) return
        synchronized(lock) {
            gone.remove(url)
            if (gone.size >= ARTWORK_MEMORY_LIMIT) gone.remove(gone.keys.first())
            gone[url] = time.markNow()
        }
    }

    fun clear() = synchronized(lock) { gone.clear() }
}

internal val GoneArtwork = GoneArtworkMemory()

internal class ShowBackgroundMemory {
    private val lock = SynchronizedObject()
    private val urls = LinkedHashMap<String, String>()

    operator fun get(show: String): String? = synchronized(lock) { urls[show] }

    fun learn(show: String, url: String?, certain: Boolean = true) {
        if (url.isNullOrBlank()) return
        synchronized(lock) {
            if (!certain && show in urls) return@synchronized
            urls.remove(show)
            if (urls.size >= ARTWORK_MEMORY_LIMIT) urls.remove(urls.keys.first())
            urls[show] = url
        }
    }

    fun learn(show: Card) {
        if (show.identity.kind in showKinds && show.identity.episode == null && show.parent_identity == null) learn(show.identity.id, show.landscape)
    }
}

// Belongs to the open connection: servers share show ids, and a held server still answers after the app has left it.
@Volatile
internal var ShowBackgrounds = ShowBackgroundMemory()
    private set

internal fun useArtworkMemory(backgrounds: ShowBackgroundMemory?) {
    ShowBackgrounds = backgrounds ?: ShowBackgroundMemory()
    GoneArtwork.clear()
}

internal fun Throwable.isGoneArtwork(): Boolean {
    val code = (this as? HttpException)?.response?.code ?: return false
    return code == 404 || code == 410
}

internal fun Throwable.isFinalArtFailure(): Boolean {
    val code = (this as? HttpException)?.response?.code ?: return false
    return isFinalRefusal(code)
}
