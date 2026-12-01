package org.viptv.app.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import io.github.peerless2012.ass.Ass
import io.github.peerless2012.ass.AssFrame
import io.github.peerless2012.ass.AssRender
import io.github.peerless2012.ass.AssTexType
import io.github.peerless2012.ass.AssTrack
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssMkvSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object LibassAvailability {
    val available: Boolean by lazy { runCatching { Ass().release() }.isSuccess }
}

internal class AssRequest(val render: AssRender, val timeMs: Long, val storageWidth: Int, val storageHeight: Int, val fontScale: Float)

// libass draws embedded MKV tracks (with their font attachments) and ASS sidecars; Media3's SubtitleView keeps every other format.
@UnstableApi
internal class Media3Libass {
    private val handler = AssHandler(AssRenderType.OVERLAY_CANVAS)
    val parsers = AssSubtitleParserFactory(handler)
    private var player: ExoPlayer? = null
    private var sidecarTrack: AssTrack? = null
    private var sidecarRender: AssRender? = null
    private var closed = false

    fun extractors(base: DefaultExtractorsFactory): ExtractorsFactory = base.withAssMkvSupport(parsers, handler)

    fun attach(player: ExoPlayer) {
        this.player = player
        handler.init(player)
    }

    val embeddedActive: Boolean get() = handler.track != null && handler.render != null
    val sidecarActive: Boolean get() = sidecarRender != null

    fun sidecar(bytes: ByteArray?) {
        sidecarRender?.release(); sidecarTrack?.release()
        sidecarRender = null; sidecarTrack = null
        if (bytes == null || closed) return
        val track = handler.ass.createTrack().also { it.readBuffer(bytes) }
        sidecarTrack = track
        sidecarRender = handler.ass.createRender().also { it.setCacheLimit(SidecarGlyphs, SidecarCacheMegabytes); it.setTrack(track) }
    }

    fun request(sidecarTimeMs: () -> Long, embeddedTimeMs: () -> Long, fontScale: Float): AssRequest? {
        val video = player?.videoSize
        val width = video?.width ?: 0
        val height = video?.height ?: 0
        sidecarRender?.let { return AssRequest(it, sidecarTimeMs(), width, height, fontScale) }
        if (handler.track == null) return null
        return handler.render?.let { AssRequest(it, embeddedTimeMs(), width, height, fontScale) }
    }

    fun close() {
        if (closed) return
        closed = true
        player?.removeListener(handler)
        sidecarRender?.release(); sidecarTrack?.release()
        sidecarRender = null; sidecarTrack = null
        handler.release()
    }

    private companion object {
        const val SidecarGlyphs = 10_000
        const val SidecarCacheMegabytes = 64
    }
}

@UnstableApi
internal class AssLayer(context: Context, private val source: () -> AssRequest?) : View(context) {
    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val paint = Paint()
    private var frame: AssFrame? = null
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
        frame = null
        super.onDetachedFromWindow()
    }

    fun close() {
        running = false
        removeCallbacks(tick)
        executor.shutdownNow()
    }

    private fun request() {
        val request = source()
        if (request == null) {
            if (frame != null) { frame = null; invalidate() }
            return
        }
        val width = width
        val height = height
        if (width <= 0 || height <= 0 || !busy.compareAndSet(false, true)) return
        try {
            executor.execute {
                val rendered = runCatching {
                    request.render.setFrameSize(width, height)
                    if (request.storageWidth > 0 && request.storageHeight > 0) request.render.setStorageSize(request.storageWidth, request.storageHeight)
                    request.render.setFontScale(request.fontScale)
                    request.render.renderFrame(request.timeMs, AssTexType.BITMAP_ALPHA)
                }.getOrNull()
                rendered?.images?.forEach { it.bitmap?.prepareToDraw() }
                post {
                    busy.set(false)
                    if (running && (rendered == null || rendered.changed != 0)) { frame = rendered; invalidate() }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { busy.set(false) }
    }

    override fun onDraw(canvas: Canvas) {
        val images = frame?.images ?: return
        canvas.save()
        canvas.translate(0f, -lift.toFloat())
        for (image in images) {
            val bitmap = image.bitmap ?: continue
            val color = image.color
            paint.color = ((0xFF - (color and 0xFF)) shl 24) or ((color ushr 8) and 0xFFFFFF)
            canvas.drawBitmap(bitmap, image.x.toFloat(), image.y.toFloat(), paint)
        }
        canvas.restore()
    }
}
