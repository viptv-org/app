package org.viptv.app.player.mpv

import androidx.compose.runtime.*
import org.jetbrains.skia.Canvas
import org.jetbrains.skiko.SkiaLayer
import org.jetbrains.skiko.SkikoRenderDelegate
import org.viptv.app.player.PlaybackInput
import java.awt.Container
import java.awt.Window
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ConcurrentLinkedQueue
import javax.swing.SwingUtilities

internal val LocalMpvHost = staticCompositionLocalOf<MpvRenderHost?> { null }

// Keep raster rendering and destruction on the owning window's AWT recording thread.
@Composable
internal fun MpvWindow(window: Window, content: @Composable () -> Unit) {
    val host = remember(window) { MpvWindowHost(window) }
    DisposableEffect(host) { host.attach(); onDispose { host.close() } }
    CompositionLocalProvider(LocalMpvHost provides host, content = content)
}

@Composable
internal fun mpvHost(): MpvRenderHost = requireNotNull(LocalMpvHost.current) { "mpv requires an owned desktop window" }

@Composable
internal fun playerWindow(): Window? = LocalMpvHost.current?.window

internal interface MpvRenderHost {
    val window: Window?
    fun session(input: PlaybackInput): MpvSession = MpvSession(input)
    fun add(renderer: MpvRenderer)
    fun leave(renderer: MpvRenderer)
    fun remove(renderer: MpvRenderer)
    fun skikoGl(): MpvGlAvailability
    fun redraw()
}

private class MpvWindowHost(override val window: Window) : MpvRenderHost {
    private val renderers = CopyOnWriteArrayList<MpvRenderer>()
    private val cleanup = ConcurrentLinkedQueue<() -> Unit>()
    private var layer: SkiaLayer? = null
    @Volatile private var closed = false
    fun attach() {
        fun find(c: Container): SkiaLayer? = (c as? SkiaLayer) ?: c.components.filterIsInstance<Container>().firstNotNullOfOrNull(::find)
        val target = requireNotNull(find(window)) { "Desktop render layer missing" }
        layer = target
        val original = requireNotNull(target.renderDelegate)
        target.renderDelegate = object : SkikoRenderDelegate {
            override fun onRender(canvas: Canvas, width: Int, height: Int, nanoTime: Long) {
                cleanUp()
                renderers.forEach { it.prepare() }
                original.onRender(canvas, width, height, nanoTime)
            }
        }
    }
    override fun add(renderer: MpvRenderer) { renderers.add(renderer); redraw() }
    override fun leave(renderer: MpvRenderer) { renderers.remove(renderer); redraw() }
    override fun remove(renderer: MpvRenderer) {
        renderers.remove(renderer)
        cleanup.add { renderer.destroy() }
        redraw()
    }
    override fun skikoGl(): MpvGlAvailability = layer?.let(::probeSkikoGl) ?: MpvGlAvailability.Unavailable
    override fun redraw() { SwingUtilities.invokeLater { if (!closed) layer?.needRender() } }
    fun close() {
        renderers.toList().forEach { it.close() }
        closed = true
        if (cleanup.isNotEmpty()) layer?.renderImmediately()
        // A window that is going away no longer renders.
        cleanUp()
        layer = null
    }
    private fun cleanUp() { while (true) cleanup.poll()?.invoke() ?: break }
}
