package org.viptv.app

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Callback
import com.sun.jna.Pointer
import java.awt.Frame
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.SwingUtilities
import org.viptv.app.player.MacObjectiveC

internal class ComposeWindowFullscreen(private val window: ComposeWindow) : NativeFullscreen {
    override val fullscreen get() = findDesktopSkiaLayer(window)?.fullscreen == true
    override val maximized get() = window.extendedState and Frame.MAXIMIZED_BOTH != 0
    override fun set(fullscreen: Boolean) { findDesktopSkiaLayer(window)?.fullscreen = fullscreen }
}

internal object MacFullscreenEvents {
    private fun interface NotificationBlock : Callback {
        fun invoke(block: Pointer, notification: Pointer)
    }

    private fun interface ToggleMethod : Callback {
        fun invoke(window: Pointer, selector: Pointer, sender: Pointer?)
    }

    private class Watch(val window: ComposeWindow, val listener: FullscreenListener)

    private val watches = CopyOnWriteArrayList<Watch>()
    private val observers: Unit by lazy {
        observe("WillEnter") { it.started(true) }
        observe("DidEnter") { it.ended(true) }
        observe("WillExit") { it.started(false) }
        observe("DidExit") { it.ended(false) }
    }
    private val nativeToggles: Boolean by lazy {
        val toggle = "toggleFullScreen:"
        val native = MacObjectiveC.implementation(MacObjectiveC.classNamed("NSWindow"), toggle)
        // Our own toggles arrive here without a sender; the green button and the system shortcut name one.
        val method = ToggleMethod { window, selector, sender ->
            if (sender == null || watches.isEmpty()) native.invokeVoid(arrayOf(window, selector, sender))
            else deliver(window) { it.toggled() }
        }
        MacObjectiveC.addMethod(MacObjectiveC.classNamed("AWTWindow_Normal"), toggle, "v@:@", method, "viptv-fullscreen")
    }

    fun watch(window: ComposeWindow, listener: FullscreenListener): () -> Unit {
        MacObjectiveC.autorelease { observers }
        runCatching { nativeToggles }.onFailure { System.err.println("VIPTV_FULLSCREEN: ${it::class.simpleName}") }
        val watch = Watch(window, listener).also(watches::add)
        return { watches.remove(watch) }
    }

    private fun observe(name: String, event: (FullscreenListener) -> Unit) {
        val center = MacObjectiveC.message(MacObjectiveC.classNamed("NSNotificationCenter"), "defaultCenter")
        val block = MacObjectiveC.globalBlock(NotificationBlock { _, notification ->
            MacObjectiveC.message(notification, "object")?.let { deliver(it, event) }
        }, "viptv-fullscreen")
        MacObjectiveC.message(center, "addObserverForName:object:queue:usingBlock:",
            MacObjectiveC.string("NSWindow${name}FullScreenNotification"), null, null, block)
    }

    private fun deliver(window: Pointer, event: (FullscreenListener) -> Unit) {
        val handle = Pointer.nativeValue(window)
        SwingUtilities.invokeLater {
            watches.filter { it.window.isDisplayable && it.window.windowHandle == handle }.forEach { event(it.listener) }
        }
    }
}
