package org.viptv.app.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssFrame
import io.github.peerless2012.ass.AssTex
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.parser.AssHeaderParser
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object LibassAvailability {
    val available: Boolean by lazy { runCatching { Ass().release() }.isSuccess }
}

internal class AssRequest(val fixed: AssRender?, val lifted: AssRender?, val timeMs: Long, val storageWidth: Int, val storageHeight: Int,
    val fontScale: Float, val current: () -> Boolean = { true }, val applied: () -> Unit = {})

private class AssPart(val track: AssTrack, val render: AssRender) {
    fun release() { render.release(); track.release() }
}

private class EmbeddedAss(val header: ByteArray, val placement: AssPlacement, val track: AssTrack)

@UnstableApi
internal class Media3Libass(cleaned: SubtitleParser.Factory, private val diagnostics: ((String) -> Unit)? = null,
    private val stats: PlaybackStats? = null) : LibassEvents {
    private val handler = AssHandler(AssRenderType.OVERLAY_CANVAS)
    val parsers: SubtitleParser.Factory = LibassParsers(AssSubtitleParserFactory(handler), cleaned, this)
    private val main = Handler(Looper.getMainLooper())
    private val embedded = ConcurrentHashMap<String, EmbeddedAss>()
    @Volatile private var failure: Throwable? = null
    @Volatile private var closed = false
    private var player: ExoPlayer? = null
    private var sidecarFixed: AssPart? = null
    private var sidecarLifted: AssPart? = null
    private var sidecarLoaded = false
    private var selected: String? = null
    private var liftedRender: AssRender? = null
    private var liftedTrack: AssTrack? = null
    private val selection = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) { selected = selectedAss(tracks) }
    }

    override val failed: Boolean get() = failure != null

    fun extractors(base: DefaultExtractorsFactory, matroskaFlags: Int = 0, picture: () -> Unit = {}): ExtractorsFactory =
        libassExtractors(base, parsers, handler, this, matroskaFlags, picture)

    fun attach(player: ExoPlayer) {
        this.player = player
        handler.init(player)
        player.addListener(selection)
    }

    val sidecarActive: Boolean get() = sidecarLoaded && !failed

    override fun fail(error: Throwable) {
        synchronized(this) { if (failure != null) return; failure = error }
        stats?.subtitleRenderer(Fallback, error.javaClass.simpleName)
        val report = diagnostics ?: return
        main.post { report("subtitle_ass_renderer=media3_fallback subtitle_ass_failure=${error.javaClass.simpleName}") }
    }

    override fun track(format: Format) {
        val id = format.id ?: return
        if (closed || format.initializationData.isEmpty()) return
        val header = AssHeaderParser.parse(format, true)
        if (embedded[id]?.header?.contentEquals(header) == true) return
        val track = handler.ass.createTrack().also { it.readBuffer(header) }
        embedded.put(id, EmbeddedAss(header, AssPlacement(header.decodeToString(), MatroskaEventFormat), track))?.track?.release()
    }

    override fun event(trackId: String, startMs: Long, durationMs: Long, data: ByteArray, offset: Int, length: Int) {
        val target = embedded[trackId]
        if (target != null && target.placement.lifts(data.decodeToString(offset, offset + length)))
            target.track.readChunk(startMs, durationMs, data, offset, length)
        else handler.readTrackDialogue(trackId, startMs, durationMs, data, offset, length)
    }

    fun sidecar(bytes: ByteArray?) {
        sidecarFixed?.release(); sidecarLifted?.release()
        sidecarFixed = null; sidecarLifted = null; sidecarLoaded = false
        if (bytes == null || closed || failed) return
        val split = AssPlacement(bytes.decodeToString()).split(bytes)
        val fixed = split.fixed?.let(::sidecarPart)
        val lifted = try { split.lifted?.let(::sidecarPart) } catch (error: Throwable) { fixed?.release(); throw error }
        sidecarFixed = fixed; sidecarLifted = lifted; sidecarLoaded = true
    }

    private fun sidecarPart(script: ByteArray): AssPart {
        val track = handler.ass.createTrack()
        return try {
            track.readBuffer(script)
            AssPart(track, handler.ass.createRender().also { it.setCacheLimit(SidecarGlyphs, SidecarCacheMegabytes); it.setTrack(track) })
        } catch (error: Throwable) { track.release(); throw error }
    }

    val embeddedActive: Boolean get() = selected != null && !failed

    fun request(sidecarTimeMs: () -> Long, embeddedTimeMs: () -> Long, fontScale: Float,
        current: () -> Boolean = { true }, applied: () -> Unit = {}): AssRequest? {
        if (failed || closed) return null
        return try {
            val video = player?.videoSize
            val width = video?.width ?: 0
            val height = video?.height ?: 0
            when {
                sidecarLoaded -> AssRequest(sidecarFixed?.render, sidecarLifted?.render, sidecarTimeMs(), width, height, fontScale, current, applied)
                handler.track == null -> null
                else -> handler.render?.let { fixed -> AssRequest(fixed, embeddedLifted(), embeddedTimeMs(), width, height, fontScale, current, applied) }
            }
        } catch (error: Throwable) { fail(error); null }
    }

    private fun embeddedLifted(): AssRender? {
        val track = selected?.let(embedded::get)?.track ?: return null
        val render = liftedRender ?: handler.ass.createRender().also { it.setCacheLimit(SidecarGlyphs, SidecarCacheMegabytes); liftedRender = it }
        if (liftedTrack !== track) { render.setTrack(track); liftedTrack = track }
        return render
    }

    private fun selectedAss(tracks: Tracks): String? = tracks.groups.firstNotNullOfOrNull { group ->
        if (group.type != C.TRACK_TYPE_TEXT) return@firstNotNullOfOrNull null
        (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let(group::getTrackFormat)
            ?.takeIf { it.sampleMimeType == MimeTypes.TEXT_SSA || it.codecs == MimeTypes.TEXT_SSA }?.id?.substringAfter(':')
    }

    fun close() {
        if (closed) return
        closed = true
        player?.removeListener(selection)
        player?.removeListener(handler)
        sidecar(null)
        liftedRender?.release(); liftedRender = null; liftedTrack = null
        embedded.values.forEach { it.track.release() }
        embedded.clear()
        handler.release()
    }

    private companion object {
        const val SidecarGlyphs = 10_000
        const val SidecarCacheMegabytes = 64
        const val Fallback = "media3_fallback"
        const val MatroskaEventFormat = "ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text"
    }
}

@UnstableApi
internal class AssLayer(context: Context, private val source: () -> AssRequest?, private val failed: (Throwable) -> Unit) : View(context) {
    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val paint = Paint()
    private var fixed: AssFrame? = null
    private var lifted: AssFrame? = null
    private var running = false
    var lift = 0
        set(value) { if (field != value) { field = value; invalidate() } }

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            request()
            postOnAnimation(this)
        }
    }

    init { setWillNotDraw(false) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        postOnAnimation(tick)
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(tick)
        fixed = null; lifted = null
        super.onDetachedFromWindow()
    }

    fun close() {
        running = false
        removeCallbacks(tick)
        executor.shutdownNow()
    }

    private class Rendered(val frame: AssFrame?) {
        fun next(current: AssFrame?) = if (frame == null || frame.changed != 0) frame else current
    }

    private fun request() {
        val request = source()
        if (request == null) {
            if (fixed != null || lifted != null) { fixed = null; lifted = null; invalidate() }
            return
        }
        val width = width
        val height = height
        if (width <= 0 || height <= 0 || !busy.compareAndSet(false, true)) return
        try {
            executor.execute {
                val result = runCatching {
                    fun render(render: AssRender?) = render?.let {
                        it.setFrameSize(width, height)
                        if (request.storageWidth > 0 && request.storageHeight > 0) it.setStorageSize(request.storageWidth, request.storageHeight)
                        it.setFontScale(request.fontScale)
                        Rendered(it.renderFrame(request.timeMs, AssTexType.BITMAP_ALPHA)?.also { frame -> frame.images?.forEach { image -> image.bitmap?.prepareToDraw() } })
                    }
                    render(request.fixed) to render(request.lifted)
                }
                post {
                    busy.set(false)
                    if (!running || !request.current()) return@post
                    result.exceptionOrNull()?.let { error ->
                        fixed = null; lifted = null; invalidate()
                        failed(error)
                        return@post
                    }
                    val (fixedResult, liftedResult) = result.getOrThrow()
                    val nextFixed = fixedResult?.next(fixed)
                    val nextLifted = liftedResult?.next(lifted)
                    if (nextFixed !== fixed || nextLifted !== lifted) { fixed = nextFixed; lifted = nextLifted; invalidate() }
                    request.applied()
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { busy.set(false) }
    }

    override fun onDraw(canvas: Canvas) {
        fixed?.images?.let { draw(canvas, it) }
        lifted?.images?.let { images ->
            canvas.save()
            canvas.translate(0f, -lift.toFloat())
            draw(canvas, images)
            canvas.restore()
        }
    }

    private fun draw(canvas: Canvas, images: Array<AssTex>) {
        for (image in images) {
            val bitmap = image.bitmap ?: continue
            val color = image.color
            paint.color = ((0xFF - (color and 0xFF)) shl 24) or ((color ushr 8) and 0xFFFFFF)
            canvas.drawBitmap(bitmap, image.x.toFloat(), image.y.toFloat(), paint)
        }
    }
}
