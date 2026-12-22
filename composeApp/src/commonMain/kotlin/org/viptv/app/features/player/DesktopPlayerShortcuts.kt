package org.viptv.app.features.player

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlin.math.roundToInt

internal const val DesktopArrowSeekMillis = 5_000L
internal const val DesktopJumpSeekMillis = 10_000L
internal const val DesktopVolumeStep = 0.05f

internal sealed interface DesktopPlayerAction {
    data object TogglePlayPause : DesktopPlayerAction
    data class SeekBy(val deltaMillis: Long) : DesktopPlayerAction
    data class VolumeBy(val delta: Float) : DesktopPlayerAction
    data object ToggleMute : DesktopPlayerAction
    data object ToggleFullscreen : DesktopPlayerAction
    data object BackOrExitFullscreen : DesktopPlayerAction
}

internal fun desktopPlayerShortcut(event: KeyEvent, controlsFocused: Boolean): DesktopPlayerAction? {
    if (event.type != KeyEventType.KeyDown) return null
    if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return null
    if (event.key == Key.Escape) return DesktopPlayerAction.BackOrExitFullscreen
    if (event.isShiftPressed) return null
    return when (event.key) {
        Key.Spacebar -> if (!controlsFocused) DesktopPlayerAction.TogglePlayPause else null
        Key.K, Key.MediaPlayPause -> DesktopPlayerAction.TogglePlayPause
        Key.DirectionLeft -> DesktopPlayerAction.SeekBy(-DesktopArrowSeekMillis)
        Key.DirectionRight -> DesktopPlayerAction.SeekBy(DesktopArrowSeekMillis)
        Key.J, Key.MediaRewind -> DesktopPlayerAction.SeekBy(-DesktopJumpSeekMillis)
        Key.L, Key.MediaFastForward -> DesktopPlayerAction.SeekBy(DesktopJumpSeekMillis)
        Key.DirectionUp -> DesktopPlayerAction.VolumeBy(DesktopVolumeStep)
        Key.DirectionDown -> DesktopPlayerAction.VolumeBy(-DesktopVolumeStep)
        Key.M -> DesktopPlayerAction.ToggleMute
        Key.F -> DesktopPlayerAction.ToggleFullscreen
        else -> null
    }
}

internal fun adjustDesktopVolume(current: Float, delta: Float): Float =
    (((current + delta) * 100f).roundToInt() / 100f).coerceIn(0f, 1f)

internal fun toggleMuteVolume(current: Float, lastUnmuted: Float): Float =
    if (current > 0f) 0f else lastUnmuted.takeIf { it > 0f } ?: 1f

internal class DesktopPlayerKeyHost {
    var handler: ((KeyEvent) -> Boolean)? = null
    var requestFocus: (() -> Unit)? = null
    var focusSearch: (() -> Unit)? = null
    var togglePlayPause: (() -> Unit)? = null
    var skipBackward: (() -> Unit)? = null
    var skipForward: (() -> Unit)? = null
    var textInputFocused: Boolean = false

    fun dispatchFallback(event: KeyEvent): Boolean =
        !textInputFocused && handler?.invoke(event) == true
}

internal val LocalDesktopPlayerKeyHost = staticCompositionLocalOf<DesktopPlayerKeyHost?> { null }

internal data class DesktopPlayerMenuActions(
    val togglePlayPause: () -> Unit,
    val skipBackward: () -> Unit,
    val skipForward: () -> Unit,
)
