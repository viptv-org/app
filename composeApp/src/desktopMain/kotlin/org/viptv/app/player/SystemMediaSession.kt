package org.viptv.app.player

import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

internal class PublishedMedia(
    val info: DesktopNowPlayingInfo,
    val playing: Boolean,
    val speed: Double,
    val commands: Set<DesktopMediaCommand>,
    val track: Long,
    val artwork: ByteArray?,
    private val takenAtMillis: Long,
) {
    val durationMillis: Long? = info.durationSeconds?.let { (it * 1000).roundToLong() }

    fun positionMillis(nowMillis: Long): Long {
        val start = (info.elapsedSeconds * 1000).roundToLong()
        val moved = if (playing && durationMillis != null) ((nowMillis - takenAtMillis).coerceAtLeast(0) * speed).toLong() else 0L
        return (start + moved).coerceIn(0L, durationMillis ?: Long.MAX_VALUE)
    }
}

internal interface SystemMediaControls {
    fun publish(media: PublishedMedia)
    fun close()
}

internal interface SystemMediaListener {
    fun opened()
    fun lost()
    fun command(command: DesktopMediaCommand, positionMillis: Long? = null)
    fun seekBy(offsetMillis: Long)
}

internal class SystemMediaSession(
    private val refreshMillis: Long? = null,
    private val nowMillis: () -> Long = ::mediaClockMillis,
    private val open: (SystemMediaListener) -> SystemMediaControls,
) : DesktopMediaSession {
    override val available = MutableStateFlow(false)
    private val tracker = NowPlayingUpdateTracker()
    private var controls: SystemMediaControls? = null
    private var listener: Listener? = null
    private var callbacks: DesktopMediaCallbacks? = null
    private var state: MediaSessionState? = null
    private var stateAtMillis = 0L
    private var publishedAtMillis = 0L
    private var published: MediaSessionMetadata? = null
    private var track = 0L
    private var artworkUrl: String? = null
    private var artworkBytes: ByteArray? = null
    private var released = false

    @Synchronized override fun update(state: MediaSessionState?, callbacks: DesktopMediaCallbacks) {
        if (released) return
        val now = nowMillis()
        this.callbacks = callbacks
        this.state = state
        stateAtMillis = now
        when (tracker.next(state, now)) {
            NowPlayingUpdate.Publish -> publish(now)
            NowPlayingUpdate.Clear -> closeControls()
            NowPlayingUpdate.None ->
                if (state?.playing == true && refreshMillis != null && now - publishedAtMillis >= refreshMillis) publish(now)
        }
    }

    @Synchronized override fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?) {
        if (released) return
        artworkUrl = artwork?.url
        artworkBytes = bytes
        if (controls != null) publish(nowMillis())
    }

    @Synchronized override fun release() {
        if (released) return
        released = true
        closeControls()
        callbacks = null
        state = null
    }

    private fun publish(now: Long) {
        val state = state ?: return
        val info = desktopNowPlayingInfo(state) ?: return
        if (published != state.metadata) {
            published = state.metadata
            track = tracks.incrementAndGet()
        }
        publishedAtMillis = now
        val controls = controls ?: open(Listener().also { listener = it }).also { controls = it }
        controls.publish(PublishedMedia(
            info = info,
            playing = state.playing,
            speed = state.position?.playbackRate ?: 1.0,
            commands = offeredCommands(state),
            track = track,
            artwork = artworkBytes?.takeIf { artworkUrl != null && artworkUrl == info.artwork?.url },
            takenAtMillis = stateAtMillis,
        ))
    }

    private fun closeControls() {
        controls?.close()
        controls = null
        listener = null
        published = null
        available.value = false
    }

    private inner class Listener : SystemMediaListener {
        private inline fun whileCurrent(block: () -> Unit) =
            synchronized(this@SystemMediaSession) { if (listener === this) block() }

        override fun opened() = whileCurrent { available.value = true }

        override fun lost() = whileCurrent { available.value = false }

        override fun command(command: DesktopMediaCommand, positionMillis: Long?) = whileCurrent { perform(command, positionMillis) }

        override fun seekBy(offsetMillis: Long) = whileCurrent {
            state?.position?.let { perform(DesktopMediaCommand.ChangePosition, it.positionMillis + offsetMillis) }
        }
    }

    private fun perform(command: DesktopMediaCommand, positionMillis: Long?) {
        val state = state ?: return
        if (command !in offeredCommands(state)) return
        val intent = mediaCommandIntent(
            command = command,
            playing = state.playing,
            positionMillis = state.position?.positionMillis ?: 0L,
            durationMillis = state.position?.durationMillis,
            eventPositionMillis = positionMillis,
            actions = state.actions,
            seekPhase = MediaSeekPhase.Begin,
        ) ?: return
        callbacks?.perform(intent)
    }

    private companion object {
        val tracks = AtomicLong()
    }
}

private val positionCommands =
    setOf(DesktopMediaCommand.ChangePosition, DesktopMediaCommand.SeekForward, DesktopMediaCommand.SeekBackward)

internal fun offeredCommands(state: MediaSessionState): Set<DesktopMediaCommand> =
    enabledMediaCommands(state.actions).let { if (state.position == null) it - positionCommands else it }

internal fun mediaClockMillis(): Long = System.nanoTime() / 1_000_000

// Two players can overlap while screens change: the next one waits until the last one has left the system.
internal val systemMediaTurn = Semaphore(1)

private val mediaFailureReported = AtomicBoolean()

internal fun reportMediaFailure(failure: Throwable) {
    if (mediaFailureReported.compareAndSet(false, true)) System.err.println("VIPTV_MEDIA_SESSION: ${failure::class.simpleName}")
}

internal const val MaxMediaArtworkEdge = 1024

internal fun mediaArtworkPng(bytes: ByteArray): ByteArray? = runCatching {
    Image.makeFromEncoded(bytes).use { image ->
        val scale = MaxMediaArtworkEdge.toFloat() / max(image.width, image.height)
        if (scale >= 1f) return@use image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes }
        val width = (image.width * scale).roundToInt().coerceAtLeast(1)
        val height = (image.height * scale).roundToInt().coerceAtLeast(1)
        Surface.makeRasterN32Premul(width, height).use { surface ->
            surface.canvas.drawImageRect(image, Rect.makeWH(image.width.toFloat(), image.height.toFloat()),
                Rect.makeWH(width.toFloat(), height.toFloat()), SamplingMode.MITCHELL, null, true)
            surface.makeImageSnapshot().use { scaled -> scaled.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } }
        }
    }
}.getOrNull()
