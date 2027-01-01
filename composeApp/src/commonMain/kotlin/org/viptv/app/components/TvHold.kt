package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val TvHoldMillis = 700L

internal val TvOkKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

// A long press can move focus into a different window while the remote is
// still repeating OK. The press belongs to the opener until its matching up.
internal class TvHoldRelease {
    private var key: Key? = null
    private var start: Long? = null

    fun take(key: Key, start: Long?) {
        this.key = key
        this.start = start
    }

    fun consumes(event: KeyEvent): Boolean {
        val pending = key ?: return false
        if (event.key != pending) {
            // A popup can take focus before a timestamp-less opener sees its release.
            if (start == null && event.type == KeyEventType.KeyDown && event.key in TvOkKeys) key = null
            return false
        }
        // Android can cancel the old window's key while the same physical
        // button keeps repeating in the popup. Wait for a new, distinct down.
        if (start != null) {
            val next = event.tvPressStart() ?: return true
            if (next == start) return true
            key = null
            return false
        }
        if (event.type == KeyEventType.KeyUp) key = null
        return true
    }
}

internal val LocalTvHoldRelease = staticCompositionLocalOf<TvHoldRelease?> { null }

// A physical down timestamp where available. Releases and repeats aren't starts.
internal expect fun KeyEvent.tvPressStart(): Long?
internal expect fun KeyEvent.isCancelledOrRepeatedTvPress(): Boolean

// A grid may attach seven controls in one frame. The timer and its scope
// are only needed for the one control that actually receives an OK press.
@Composable
internal fun Modifier.tvHold(enabled: Boolean = true, holdMillis: Long = TvHoldMillis, onHold: () -> Unit): Modifier =
    this then TvHoldElement(enabled, holdMillis, onHold)

private data class TvHoldElement(val enabled: Boolean, val holdMillis: Long, val onHold: () -> Unit) :
    ModifierNodeElement<TvHoldNode>() {
    override fun create() = TvHoldNode(enabled, holdMillis, onHold)
    override fun update(node: TvHoldNode) = node.update(enabled, holdMillis, onHold)
    override fun InspectorInfo.inspectableProperties() { name = "tvHold" }
}

private class TvHoldNode(private var enabled: Boolean, private var holdMillis: Long, private var hold: () -> Unit) :
    Modifier.Node(), FocusEventModifierNode, KeyInputModifierNode, CompositionLocalConsumerModifierNode {
    private var down = false
    private var held = false
    private var job: Job? = null

    fun update(enabled: Boolean, holdMillis: Long, onHold: () -> Unit) {
        // A popup may take the matching key-up. Re-enabling starts a fresh press.
        if (this.enabled != enabled) {
            if (enabled) reset() else job?.cancel()
        }
        this.enabled = enabled
        this.holdMillis = holdMillis
        hold = onHold
    }

    private fun reset() {
        down = false
        held = false
        job?.cancel()
        job = null
    }

    override fun onFocusEvent(focusState: FocusState) { if (!focusState.isFocused) reset() }
    override fun onDetach() = reset()
    override fun onReset() = reset()
    override fun onKeyEvent(event: KeyEvent) = false

    override fun onPreKeyEvent(event: KeyEvent): Boolean {
        if (event.key !in TvOkKeys) return false
        if (event.type == KeyEventType.KeyDown) {
            if (!enabled) return false
            if (down) return true
            val key = event.key
            val start = event.tvPressStart()
            down = true
            job = coroutineScope.launch {
                delay(holdMillis)
                if (down && enabled) {
                    val release = currentValueOf(LocalTvHoldRelease)
                    if (release == null) held = true else {
                        release.take(key, start)
                        down = false
                    }
                    hold()
                }
            }
            return false
        }
        val suppress = down && held
        reset()
        return suppress
    }
}
