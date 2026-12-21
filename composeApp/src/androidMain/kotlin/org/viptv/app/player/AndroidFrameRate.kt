package org.viptv.app.player

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.SurfaceView
import android.view.Window
import kotlin.math.abs

internal data class DisplayRefreshMode(
    val id: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

private val refreshMultipliers = listOf(1f, 2f, 2.5f, 3f, 4f, 5f, 6f)
private const val refreshTolerance = 0.005f
private const val refreshTierEpsilon = 1e-5f
private const val refreshTieEpsilon = 0.001f
private const val displaySwitchSettleMillis = 2_000L

internal fun selectDisplayMode(modes: List<DisplayRefreshMode>, frameRate: Float, width: Int, height: Int): DisplayRefreshMode? {
    if (!frameRate.isFinite() || frameRate <= 0f) return null
    var best: DisplayRefreshMode? = null
    var bestError = Float.MAX_VALUE
    for (mode in modes) {
        if (mode.width != width || mode.height != height) continue
        if (!mode.refreshRate.isFinite() || mode.refreshRate <= 0f) continue
        for (multiplier in refreshMultipliers) {
            val target = frameRate * multiplier
            val error = abs(mode.refreshRate - target) / target
            if (error > refreshTolerance) continue
            val current = best
            val better = current == null ||
                error < bestError - refreshTierEpsilon ||
                (abs(error - bestError) <= refreshTierEpsilon &&
                    (mode.refreshRate < current.refreshRate - refreshTieEpsilon ||
                        (abs(mode.refreshRate - current.refreshRate) <= refreshTieEpsilon && mode.id < current.id)))
            if (better) {
                best = mode
                bestError = error
            }
        }
    }
    return best
}

internal class AndroidDisplayFrameRate {
    private val handler = Handler(Looper.getMainLooper())
    private var savedModeId: Int? = null
    private var matchedWindow: Window? = null
    private var matchedSurface: SurfaceView? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var timeout: Runnable? = null
    private var onSettled: (() -> Unit)? = null

    fun apply(activity: Activity, surfaceView: SurfaceView?, frameRate: Float, settle: () -> Unit) {
        if (!frameRate.isFinite() || frameRate <= 0f) {
            settle()
            return
        }
        val display = activity.windowManager.defaultDisplay
        val current = display.mode
        val modes = display.supportedModes.map {
            DisplayRefreshMode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
        }
        val target = selectDisplayMode(modes, frameRate, current.physicalWidth, current.physicalHeight)
        if (target == null) {
            settle()
            return
        }
        matchedSurface = surfaceView
        applySurfaceFrameRate(surfaceView, frameRate)
        if (target.id == current.modeId) {
            settle()
            return
        }
        val window = activity.window
        matchedWindow = window
        if (savedModeId == null) savedModeId = window.attributes.preferredDisplayModeId
        clearWait()
        onSettled = settle
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                val modeId = runCatching { activity.windowManager.defaultDisplay.mode.modeId }.getOrNull()
                if (modeId == target.id) finishWait()
            }
        }
        displayListener = listener
        val manager = activity.getSystemService(DisplayManager::class.java)
        displayManager = manager
        manager.registerDisplayListener(listener, handler)
        val task = Runnable { finishWait() }
        timeout = task
        handler.postDelayed(task, displaySwitchSettleMillis)
        window.attributes = window.attributes.apply { preferredDisplayModeId = target.id }
    }

    fun restore(activity: Activity?, surfaceView: SurfaceView?) {
        if (onSettled != null) finishWait()
        clearSurfaceFrameRate(surfaceView ?: matchedSurface)
        matchedSurface = null
        val modeId = savedModeId ?: return
        savedModeId = null
        val window = activity?.window ?: matchedWindow
        matchedWindow = null
        if (window != null) window.attributes = window.attributes.apply { preferredDisplayModeId = modeId }
    }

    private fun finishWait() {
        val callback = onSettled
        clearWait()
        callback?.invoke()
    }

    private fun clearWait() {
        displayListener?.let { listener -> displayManager?.unregisterDisplayListener(listener) }
        displayListener = null
        displayManager = null
        timeout?.let { handler.removeCallbacks(it) }
        timeout = null
        onSettled = null
    }

    private fun applySurfaceFrameRate(surfaceView: SurfaceView?, frameRate: Float) {
        val surface = surfaceView?.holder?.surface?.takeIf { it.isValid } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
        }
    }

    private fun clearSurfaceFrameRate(surfaceView: SurfaceView?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val surface = surfaceView?.holder?.surface?.takeIf { it.isValid } ?: return
        runCatching { surface.clearFrameRate() }
    }
}
