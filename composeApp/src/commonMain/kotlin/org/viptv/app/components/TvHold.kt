package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val TvHoldMillis = 700L

private val TvHoldKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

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
    Modifier.Node(), FocusEventModifierNode, KeyInputModifierNode {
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
        if (event.key !in TvHoldKeys) return false
        if (event.type == KeyEventType.KeyDown) {
            if (!enabled || down) return false
            down = true
            job = coroutineScope.launch {
                delay(holdMillis)
                if (down && enabled) {
                    held = true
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
