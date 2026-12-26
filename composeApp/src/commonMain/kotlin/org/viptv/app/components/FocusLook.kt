package org.viptv.app.components

import androidx.compose.foundation.Indication
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

internal fun Modifier.onFocusLook(changed: (Boolean) -> Unit): Modifier = this then FocusLookElement(changed)

private data class FocusLookElement(val changed: (Boolean) -> Unit) : ModifierNodeElement<FocusLookNode>() {
    override fun create() = FocusLookNode(changed)
    override fun update(node: FocusLookNode) { node.changed = changed }
    override fun InspectorInfo.inspectableProperties() { name = "onFocusLook" }
}

private class FocusLookNode(var changed: (Boolean) -> Unit) : Modifier.Node(), FocusEventModifierNode, ObserverModifierNode,
    CompositionLocalConsumerModifierNode {
    private var focused = false
    private var looksFocused: Boolean? = null

    override fun onFocusEvent(focusState: FocusState) {
        focused = focusState.isFocused
        report()
    }

    override fun onObservedReadsChanged() = report()

    override fun onDetach() {
        focused = false
        looksFocused = null
    }

    private fun report() {
        if (!isAttached) return
        var drawn = false
        if (focused) observeReads { drawn = currentValueOf(LocalKeyboardFocusVisible).holdsRemote }
        if (drawn == looksFocused) return
        looksFocused = drawn
        changed(drawn)
    }
}

private val NoCaret = SolidColor(Color.Transparent)

@Composable
internal fun Brush.asCaret(): Brush = if (LocalKeyboardFocusVisible.current.holdsRemote) this else NoCaret

@Composable
internal fun TextFieldColors.withFocusLookCaret(): TextFieldColors = if (LocalKeyboardFocusVisible.current.holdsRemote) this
    else copy(cursorColor = Color.Transparent, errorCursorColor = Color.Transparent)

@Composable
internal fun rememberFocusLookInteractions(provided: MutableInteractionSource? = null): MutableInteractionSource {
    val remote = LocalKeyboardFocusVisible.current
    return remember(provided, remote) { provided ?: if (remote.alwaysVisible) FocusLookInteractions(remote) else MutableInteractionSource() }
}

@Composable
internal fun focusLookIndication(): Indication {
    val shown = LocalIndication.current
    return remember(shown) { if (shown is IndicationNodeFactory) FocusLookIndication(shown) else shown }
}

private data class FocusLookIndication(private val shown: IndicationNodeFactory) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = FocusLookIndicationNode(interactionSource, shown)
}

private class FocusLookIndicationNode(private val source: InteractionSource, private val shown: IndicationNodeFactory) : DelegatingNode(),
    CompositionLocalConsumerModifierNode {
    private var attached: DelegatableNode? = null

    override fun onAttach() {
        val remote = currentValueOf(LocalKeyboardFocusVisible)
        if (!remote.alwaysVisible) {
            attached = delegate(shown.create(source))
            return
        }
        // The press that creates this node follows at once: a merged flow would start listening after it.
        val look = MutableInteractionSource()
        val focus = FocusLook(remote)
        attached = delegate(shown.create(look))
        coroutineScope.launch { source.interactions.collect { if (!focus.keeps(it)) look.emit(it) } }
        coroutineScope.launch { focus.shown.collect { look.emit(it) } }
    }

    override fun onDetach() {
        attached?.let(::undelegate)
        attached = null
    }
}

private class FocusLook(private val remote: KeyboardFocusVisibility) {
    private var focus by mutableStateOf<FocusInteraction.Focus?>(null)

    val shown: Flow<Interaction> = flow {
        var shown: FocusInteraction.Focus? = null
        snapshotFlow { focus.takeIf { remote.holdsRemote } }.collect { next ->
            shown?.let { emit(FocusInteraction.Unfocus(it)) }
            next?.let { emit(it) }
            shown = next
        }
    }

    fun keeps(interaction: Interaction): Boolean {
        when (interaction) {
            is FocusInteraction.Focus -> focus = interaction
            is FocusInteraction.Unfocus -> if (focus === interaction.focus) focus = null
            else -> return false
        }
        return true
    }
}

private class FocusLookInteractions(remote: KeyboardFocusVisibility) : MutableInteractionSource {
    private val focus = FocusLook(remote)
    private val others = MutableInteractionSource()

    override val interactions: Flow<Interaction> = merge(others.interactions, focus.shown)

    override suspend fun emit(interaction: Interaction) { if (!focus.keeps(interaction)) others.emit(interaction) }

    override fun tryEmit(interaction: Interaction): Boolean = focus.keeps(interaction) || others.tryEmit(interaction)
}
