package org.viptv.app

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Callback
import com.sun.jna.Pointer
import java.awt.Frame
import javax.swing.SwingUtilities
import org.viptv.app.player.MacObjectiveC

internal class ComposeWindowFullscreen(private val window: ComposeWindow) : NativeFullscreen {
    override val fullscreen get() = findDesktopSkiaLayer(window)?.fullscreen == true
    override val maximized get() = window.extendedState and Frame.MAXIMIZED_BOTH != 0
    override fun set(fullscreen: Boolean) { findDesktopSkiaLayer(window)?.fullscreen = fullscreen }
}

private fun interface NotificationBlock : Callback {
    fun invoke(block: Pointer, notification: Pointer)
}

internal fun observeMacFullscreen(window: ComposeWindow, started: (fullscreen: Boolean) -> Unit,
    ended: (fullscreen: Boolean) -> Unit): () -> Unit = MacObjectiveC.autorelease {
    val center = MacObjectiveC.message(MacObjectiveC.classNamed("NSNotificationCenter"), "defaultCenter")
    fun observe(name: String, action: () -> Unit): Pointer? {
        val block = MacObjectiveC.globalBlock(NotificationBlock { _, notification ->
            val source = Pointer.nativeValue(MacObjectiveC.message(notification, "object"))
            SwingUtilities.invokeLater { if (window.isDisplayable && source == window.windowHandle) action() }
        }, "viptv-fullscreen")
        return MacObjectiveC.message(MacObjectiveC.message(center, "addObserverForName:object:queue:usingBlock:",
            MacObjectiveC.string("NSWindow${name}FullScreenNotification"), null, null, block), "retain")
    }
    val observers = listOf(
        observe("WillEnter") { started(true) },
        observe("DidEnter") { ended(true) },
        observe("WillExit") { started(false) },
        observe("DidExit") { ended(false) },
    )
    return@autorelease {
        for (observer in observers) {
            MacObjectiveC.messageVoid(center, "removeObserver:", observer)
            MacObjectiveC.release(observer)
        }
    }
}
