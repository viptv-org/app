package org.viptv.app

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener

internal object ObjectiveC {
    private val library = NativeLibrary.getInstance("objc")
    private val send = library.getFunction("objc_msgSend")

    fun type(name: String): Pointer = library.getFunction("objc_getClass").invokePointer(arrayOf(name))
    fun selector(name: String): Pointer = library.getFunction("sel_registerName").invokePointer(arrayOf(name))
    fun call(target: Pointer, name: String, vararg arguments: Any?): Pointer? =
        send.invokePointer(arrayOf(target, selector(name), *arguments))
    fun string(value: String): Pointer? = call(type("NSString"), "stringWithUTF8String:", value)
}

internal enum class TitleBarDoubleClick { Maximize, Minimize, None }

internal fun titleBarDoubleClickSetting(value: String?): TitleBarDoubleClick = when (value) {
    "Minimize" -> TitleBarDoubleClick.Minimize
    "None" -> TitleBarDoubleClick.None
    else -> TitleBarDoubleClick.Maximize
}

internal fun macTitleBarDoubleClick(): TitleBarDoubleClick = titleBarDoubleClickSetting(runCatching {
    ObjectiveC.call(ObjectiveC.type("NSUserDefaults"), "standardUserDefaults")
        ?.let { ObjectiveC.call(it, "stringForKey:", ObjectiveC.string("AppleActionOnDoubleClick")) }
        ?.let { ObjectiveC.call(it, "UTF8String") }?.getString(0, "UTF-8")
}.getOrNull())

// AppKit reads this while it builds the menu bar, so it must run before anything starts AWT.
internal fun disableAppKitFullscreenMenuItem() {
    runCatching {
        NativeLibrary.getInstance("Foundation")
        ObjectiveC.call(ObjectiveC.type("NSUserDefaults"), "standardUserDefaults")?.let {
            ObjectiveC.call(it, "setBool:forKey:", 0, ObjectiveC.string("NSFullScreenMenuItemEverywhere"))
        }
    }
}

// AppKit drags a window from its native title band even when the press lands on our search field or buttons.
internal fun disableNativeTitleBarDrag(window: ComposeWindow): () -> Unit {
    fun apply() {
        if (!window.isDisplayable) return
        val handle = runCatching { window.windowHandle }.getOrDefault(0L)
        if (handle == 0L) return
        // A nil object reads as NO for setMovable:.
        ObjectiveC.call(Pointer(handle), "performSelectorOnMainThread:withObject:waitUntilDone:",
            ObjectiveC.selector("setMovable:"), Pointer.NULL, 0)
    }
    val listener = HierarchyListener { event ->
        val mask = (HierarchyEvent.DISPLAYABILITY_CHANGED or HierarchyEvent.SHOWING_CHANGED).toLong()
        if (event.changeFlags and mask != 0L) apply()
    }
    window.addHierarchyListener(listener)
    apply()
    return { window.removeHierarchyListener(listener) }
}
