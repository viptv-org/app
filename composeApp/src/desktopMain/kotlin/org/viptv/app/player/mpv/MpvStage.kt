package org.viptv.app.player.mpv

import androidx.compose.runtime.*
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.skia.Rect
import org.viptv.app.player.*
import java.awt.Window
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val DrawnLimitMillis = 1_500L
// A window draws before the system shows it.
private const val MappedMillis = 80L

internal val LocalMpvStage = staticCompositionLocalOf<MpvStage?> { null }

@Stable
internal class MpvStage {
    var playbacks by mutableStateOf(emptyList<MpvPlayback>()); private set

    fun playback(input: PlaybackInput, viewer: MpvViewer): MpvPlayback =
        playbacks.firstOrNull { it.input === input && !it.closed } ?: MpvPlayback(input, viewer.host.session(input), viewer)

    fun attach(playback: MpvPlayback) { if (playback !in playbacks) playbacks += playback }
    fun settle(playback: MpvPlayback) { if (playback.closed) playbacks -= playback }
    var drawn: ((Window?, Long, Long) -> Unit)? = null
    var wantsPause: (PlaybackInput) -> Boolean? = { null }
    val latest: MpvPlayback? get() = playbacks.lastOrNull { !it.closed }
    suspend fun awaitDrawn(window: () -> Window?) {
        withTimeoutOrNull(DrawnLimitMillis) { snapshotFlow { window()?.let(::shows) == true }.first { it } }
        delay(MappedMillis)
    }
    fun shows(window: Window): Boolean = playbacks.any { playback -> playback.viewers.any { it.host.window === window && it.shown } }
}

@Composable
internal fun MpvStageContent(stage: MpvStage) = stage.playbacks.forEach { playback -> key(playback) { MpvPlaybackEffects(playback, stage.wantsPause) } }

@Stable
internal class MpvViewer(val host: MpvRenderHost, paused: Boolean, fill: Boolean, look: CaptionLook, cover: CaptionCover, observe: (PlayerFact) -> Unit, commands: Flow<PlayerCommand>) {
    var paused by mutableStateOf(paused)
    var fill by mutableStateOf(fill)
    var look by mutableStateOf(look)
    var cover by mutableStateOf(cover)
    var observe by mutableStateOf(observe)
    var commands by mutableStateOf(commands)
    var shown by mutableStateOf(false)
    var size = IntSize.Zero
}

@Stable
internal class MpvPlayback(val input: PlaybackInput, val session: MpvSession, viewer: MpvViewer) {
    private val windows = MpvWindows()
    private var started = false
    var viewers by mutableStateOf(listOf(viewer)); private set
    var closed = false; private set
    var revision by mutableLongStateOf(0); private set
    val renderer = MpvRenderer(session, windows) { revision++ }
    val presented = AtomicBoolean(false)
    val lastDrawn = AtomicLong(0)
    val subtitleFiles = mutableListOf<File>()
    val slateDetector = ErrorSlateDetector(input.durationMillis)
    val slateWarm = AtomicBoolean(false)
    var scope: CoroutineScope? = null

    val viewer: MpvViewer get() = viewers.last()
    private val largest: MpvViewer get() = viewers.maxBy { it.size.width.toLong() * it.size.height }
    fun tell(fact: PlayerFact) { if (!closed) viewer.observe(fact) }

    fun attach(viewer: MpvViewer) {
        if (viewer !in viewers) viewers += viewer
        windows.enter(viewer.host)
        if (!started) { started = true; renderer.start() }
        resize()
    }

    fun leave(viewer: MpvViewer) {
        if (closed) return
        val remaining = viewers - viewer
        if (remaining.isEmpty()) {
            closed = true
            input.stats.stalled(false)
            renderer.close()
            subtitleFiles.forEach { it.delete() }
        } else {
            viewers = remaining
            if (remaining.none { it.host === viewer.host }) windows.leave(viewer.host)
            resize()
        }
    }

    fun resize() {
        val size = largest.size
        renderer.desiredWidth = size.width
        renderer.desiredHeight = size.height
        windows.redraw()
    }

    // Two windows share one frame, made for the shape of the larger one.
    fun placement(viewer: MpvViewer, imageWidth: Float, imageHeight: Float, width: Float, height: Float): Pair<Rect, Rect> = when {
        viewers.size == 1 -> Rect.makeWH(imageWidth, imageHeight) to Rect.makeWH(width, height)
        viewer !== largest || viewer.fill -> centredPart(imageWidth, imageHeight, width / height) to Rect.makeWH(width, height)
        else -> Rect.makeWH(imageWidth, imageHeight) to centredPart(width, height, imageWidth / imageHeight)
    }

    fun present(positionMillis: Long, atNanos: Long) {
        if (presented.compareAndSet(false, true)) scope?.launch {
            tell(input.mediaProgress(positionMillis, session.state.value.durationMs))
            tell(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted, atNanos, exact = false, statesEnd = session.state.value.statesEnd))
        }
    }
}

internal fun centredPart(width: Float, height: Float, ratio: Float): Rect {
    val partWidth = minOf(width, height * ratio)
    val partHeight = minOf(height, width / ratio)
    return Rect.makeXYWH((width - partWidth) / 2, (height - partHeight) / 2, partWidth, partHeight)
}

private class MpvWindows : MpvRenderHost {
    private val hosts = CopyOnWriteArrayList<MpvRenderHost>()
    private var renderer: MpvRenderer? = null
    override val window: Window? get() = hosts.lastOrNull()?.window
    fun enter(host: MpvRenderHost) { if (hosts.addIfAbsent(host)) renderer?.let(host::add) }
    fun leave(host: MpvRenderHost) { if (hosts.remove(host)) renderer?.let(host::leave) }
    override fun add(renderer: MpvRenderer) { this.renderer = renderer; hosts.forEach { it.add(renderer) } }
    override fun leave(renderer: MpvRenderer) = hosts.forEach { it.leave(renderer) }
    override fun remove(renderer: MpvRenderer) {
        hosts.drop(1).forEach { it.leave(renderer) }
        hosts.firstOrNull()?.remove(renderer)
    }
    override fun skikoGl(): MpvGlAvailability = hosts.firstOrNull()?.skikoGl() ?: MpvGlAvailability.Unavailable
    override fun redraw() = hosts.forEach { it.redraw() }
}
