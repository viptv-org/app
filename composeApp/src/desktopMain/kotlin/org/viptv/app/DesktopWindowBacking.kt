package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import com.sun.jna.ptr.PointerByReference
import org.jetbrains.skiko.SkiaLayer
import java.awt.Color as AwtColor
import java.awt.Component
import java.awt.Container
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.Window as AwtWindow
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.SwingUtilities

internal interface DesktopX11 : Library {
    fun XOpenDisplay(name: String?): Pointer?
    fun XCloseDisplay(display: Pointer): Int
    fun XDefaultRootWindow(display: Pointer): NativeLong
    fun XGetGeometry(
        display: Pointer,
        drawable: NativeLong,
        rootReturn: NativeLongByReference,
        xReturn: IntByReference,
        yReturn: IntByReference,
        widthReturn: IntByReference,
        heightReturn: IntByReference,
        borderWidthReturn: IntByReference,
        depthReturn: IntByReference,
    ): Int
    fun XQueryTree(
        display: Pointer,
        window: NativeLong,
        rootReturn: NativeLongByReference,
        parentReturn: NativeLongByReference,
        childrenReturn: PointerByReference,
        nChildrenReturn: IntByReference,
    ): Int
    fun XChangeWindowAttributes(display: Pointer, window: NativeLong, valueMask: NativeLong, attributes: Pointer): Int
    fun XSetWindowBackground(display: Pointer, window: NativeLong, backgroundPixel: NativeLong): Int
    fun XFlush(display: Pointer): Int
    fun XFree(data: Pointer): Int

    companion object {
        val api: DesktopX11 by lazy { Native.load("libX11.so.6", DesktopX11::class.java) }
    }
}

internal interface X11BackingOps {
    fun defaultRootWindow(): Long
    fun queryChildren(window: Long): List<Long>
    fun windowDepth(window: Long): Int?
    fun setWindowBackground(window: Long, pixel: Long)
    fun keepContentOnResize(window: Long)
    fun flush()
}

private class LibX11BackingOps(
    private val api: DesktopX11,
    private val display: Pointer,
) : X11BackingOps {
    override fun defaultRootWindow(): Long = api.XDefaultRootWindow(display).toLong()

    override fun queryChildren(window: Long): List<Long> {
        val root = NativeLongByReference()
        val parent = NativeLongByReference()
        val childrenRef = PointerByReference()
        val count = IntByReference()
        val status = api.XQueryTree(display, NativeLong(window, true), root, parent, childrenRef, count)
        val ptr = childrenRef.value
        return try {
            if (status == 0 || ptr == null || count.value <= 0) {
                emptyList()
            } else {
                val n = count.value.coerceAtMost(MAX_X11_TREE_WINDOWS)
                List(n) { index -> ptr.getNativeLong(index.toLong() * NativeLong.SIZE).toLong() }
            }
        } finally {
            if (ptr != null) api.XFree(ptr)
        }
    }

    override fun windowDepth(window: Long): Int? {
        val root = NativeLongByReference()
        val x = IntByReference()
        val y = IntByReference()
        val w = IntByReference()
        val h = IntByReference()
        val border = IntByReference()
        val depth = IntByReference()
        val status = api.XGetGeometry(display, NativeLong(window, true), root, x, y, w, h, border, depth)
        return if (status != 0 && depth.value > 0) depth.value else null
    }

    override fun setWindowBackground(window: Long, pixel: Long) {
        api.XSetWindowBackground(display, NativeLong(window, true), NativeLong(pixel, true))
    }

    override fun keepContentOnResize(window: Long) {
        Memory(X_SET_WINDOW_ATTRIBUTES_BYTES).use { attributes ->
            attributes.clear()
            attributes.setInt(BIT_GRAVITY_OFFSET, NORTH_WEST_GRAVITY)
            api.XChangeWindowAttributes(display, NativeLong(window, true), NativeLong(CW_BIT_GRAVITY), attributes)
        }
    }

    override fun flush() {
        api.XFlush(display)
    }
}

private const val MAX_X11_TREE_WINDOWS = 64
private const val X_SET_WINDOW_ATTRIBUTES_BYTES = 112L
private const val BIT_GRAVITY_OFFSET = 32L
private const val CW_BIT_GRAVITY = 1L shl 4
private const val NORTH_WEST_GRAVITY = 1

internal fun x11BackgroundPixel(color: AwtColor, depth: Int): Long {
    val r = (color.red and 0xFF).toLong()
    val g = (color.green and 0xFF).toLong()
    val b = (color.blue and 0xFF).toLong()
    return when (depth) {
        32 -> 0xFF000000L or (r shl 16) or (g shl 8) or b
        16 -> ((r shr 3) shl 11) or ((g shr 2) shl 5) or (b shr 3)
        15 -> ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
        else -> (r shl 16) or (g shl 8) or b
    }
}

internal fun applyX11WindowBackground(
    seedHandles: Collection<Long>,
    color: AwtColor,
    alreadyConfigured: MutableSet<Long>,
    ops: X11BackingOps,
): Set<Long> {
    val rootWindow = ops.defaultRootWindow()
    val discovered = LinkedHashSet<Long>()
    val queue = ArrayDeque<Long>()

    fun enqueue(handle: Long) {
        if (handle == 0L || handle == rootWindow) return
        if (discovered.size >= MAX_X11_TREE_WINDOWS) return
        if (discovered.add(handle)) queue.addLast(handle)
    }

    seedHandles.forEach(::enqueue)
    while (queue.isNotEmpty() && discovered.size < MAX_X11_TREE_WINDOWS) {
        val current = queue.removeFirst()
        ops.queryChildren(current).forEach(::enqueue)
    }

    val applied = LinkedHashSet<Long>()
    for (handle in discovered) {
        if (handle in alreadyConfigured) continue
        val depth = ops.windowDepth(handle) ?: 24
        val pixel = x11BackgroundPixel(color, depth)
        ops.setWindowBackground(handle, pixel)
        ops.keepContentOnResize(handle)
        alreadyConfigured.add(handle)
        applied.add(handle)
    }
    if (applied.isNotEmpty()) {
        ops.flush()
    }
    return applied
}

internal fun collectDesktopNativeWindowHandles(window: AwtWindow): Set<Long> {
    if (!window.isDisplayable) return emptySet()
    val handles = LinkedHashSet<Long>()
    fun addIfValid(handle: Long) {
        if (handle != 0L) handles.add(handle)
    }

    addIfValid(runCatching { Native.getWindowID(window) }.getOrDefault(0L))
    if (window is ComposeWindow) {
        addIfValid(runCatching { window.windowHandle }.getOrDefault(0L))
    }

    fun walk(component: Component) {
        if (component is SkiaLayer && component.isDisplayable) {
            addIfValid(runCatching { component.windowHandle }.getOrDefault(0L))
            addIfValid(runCatching { component.contentHandle }.getOrDefault(0L))
            val backed = component.component as? Component
            if (backed != null && backed.isDisplayable) {
                addIfValid(runCatching { Native.getComponentID(backed) }.getOrDefault(0L))
            }
        }
        if (component is Container) {
            component.components.forEach(::walk)
        }
    }
    walk(window)
    return handles
}

internal fun findDesktopSkiaLayer(root: Component): SkiaLayer? {
    if (root is SkiaLayer) return root
    if (root is Container) {
        for (child in root.components) {
            findDesktopSkiaLayer(child)?.let { return it }
        }
    }
    return null
}

internal fun applyLinuxX11WindowBackground(
    window: AwtWindow,
    color: AwtColor,
    alreadyConfigured: MutableSet<Long>,
): Set<Long> {
    if (!Platform.isLinux() || GraphicsEnvironment.isHeadless() || !window.isDisplayable) {
        return emptySet()
    }
    val seeds = collectDesktopNativeWindowHandles(window)
    if (seeds.isEmpty()) return emptySet()
    val api = runCatching { DesktopX11.api }.getOrNull() ?: return emptySet()
    // Ensure AWT has flushed peer XCreateWindow requests before configuring them on our X11 display connection.
    runCatching { Toolkit.getDefaultToolkit().sync() }
    val display = api.XOpenDisplay(null) ?: return emptySet()
    return try {
        applyX11WindowBackground(seeds, color, alreadyConfigured, LibX11BackingOps(api, display))
    } finally {
        api.XCloseDisplay(display)
    }
}

internal class DesktopWindowResizeSynchronizer(
    private val syncBackgrounds: (forceNativeRefresh: Boolean) -> Unit,
    private val validateLayout: () -> Unit,
    private val canRenderImmediately: () -> Boolean,
    private val renderImmediately: () -> Unit,
) {
    private var renderingResize = false

    fun onHierarchyOrVisibilityChanged() {
        syncBackgrounds(true)
    }

    fun onResized() {
        if (renderingResize) return
        renderingResize = true
        try {
            validateLayout()
            syncBackgrounds(false)
            if (canRenderImmediately()) {
                renderImmediately()
            }
        } finally {
            renderingResize = false
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun installDesktopWindowResizeBacking(
    window: AwtWindow,
    color: AwtColor,
): () -> Unit {
    if (!GraphicsEnvironment.isHeadless()) {
        runCatching { Toolkit.getDefaultToolkit().setDynamicLayout(true) }
    }

    val configuredX11Handles = LinkedHashSet<Long>()
    var configuredSkiaLayer: SkiaLayer? = null

    fun syncBackgrounds(forceNativeRefresh: Boolean) {
        applyDesktopWindowBackground(window, color)
        if (!Platform.isLinux()) return
        if (!window.isDisplayable) {
            configuredX11Handles.clear()
            configuredSkiaLayer = null
            return
        }
        val currentSkiaLayer = findDesktopSkiaLayer(window)?.takeIf { it.isDisplayable }
        val layerChanged = currentSkiaLayer != null && currentSkiaLayer !== configuredSkiaLayer
        if (forceNativeRefresh || configuredX11Handles.isEmpty() || layerChanged) {
            applyLinuxX11WindowBackground(window, color, configuredX11Handles)
            if (currentSkiaLayer != null) {
                configuredSkiaLayer = currentSkiaLayer
            }
        }
    }

    fun canRenderImmediately(): Boolean {
        if (!Platform.isLinux() || !SwingUtilities.isEventDispatchThread()) return false
        if (!window.isDisplayable || !window.isShowing || window.width <= 0 || window.height <= 0) return false
        val layer = findDesktopSkiaLayer(window) ?: return false
        return layer.isDisplayable && layer.isShowing && layer.width > 0 && layer.height > 0 && layer.renderDelegate != null
    }

    fun renderImmediately() {
        runCatching {
            if (window is ComposeWindow) {
                window.renderImmediately()
            } else {
                findDesktopSkiaLayer(window)?.renderImmediately()
            }
        }
    }

    val synchronizer = DesktopWindowResizeSynchronizer(
        syncBackgrounds = ::syncBackgrounds,
        validateLayout = { window.validate() },
        canRenderImmediately = ::canRenderImmediately,
        renderImmediately = ::renderImmediately,
    )

    var disposed = false

    val windowListener = object : WindowAdapter() {
        override fun windowOpened(e: WindowEvent?) {
            synchronizer.onHierarchyOrVisibilityChanged()
            SwingUtilities.invokeLater {
                if (!disposed) synchronizer.onHierarchyOrVisibilityChanged()
            }
        }
    }
    val hierarchyListener = HierarchyListener { event ->
        val mask = (HierarchyEvent.DISPLAYABILITY_CHANGED or HierarchyEvent.SHOWING_CHANGED).toLong()
        if ((event.changeFlags and mask) != 0L) {
            synchronizer.onHierarchyOrVisibilityChanged()
        }
    }
    val componentListener = object : ComponentAdapter() {
        override fun componentShown(e: ComponentEvent?) {
            synchronizer.onHierarchyOrVisibilityChanged()
        }

        override fun componentResized(e: ComponentEvent?) {
            synchronizer.onResized()
        }
    }

    window.addWindowListener(windowListener)
    window.addHierarchyListener(hierarchyListener)
    window.addComponentListener(componentListener)
    synchronizer.onHierarchyOrVisibilityChanged()

    return {
        disposed = true
        window.removeWindowListener(windowListener)
        window.removeHierarchyListener(hierarchyListener)
        window.removeComponentListener(componentListener)
        configuredX11Handles.clear()
        configuredSkiaLayer = null
    }
}
