package org.viptv.app.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusRequesterModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.requestFocus
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.TraversableNode
import androidx.compose.ui.node.traverseAncestors
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

@Stable
internal class ScreenCovers {
    private var up by mutableIntStateOf(0)
    private var focused: FocusReturnNode? = null
    var left by mutableStateOf<LeftPage?>(null)
        private set
    var focusBesides = false
    val covered: Boolean get() = up > 0

    fun raise() { if (up++ == 0 && left == null) left = LeftPage(focused) }
    fun lower() { up-- }
    fun returned() { left = null }

    fun focusChanged(control: FocusReturnNode, hasIt: Boolean) {
        if (hasIt) focused = control else if (focused === control) focused = null
    }
}

internal class LeftPage(private val control: FocusReturnNode?) {
    fun returnFocus(): Boolean = control?.takeFocus() == true
}

internal val LocalScreenCovers = staticCompositionLocalOf<ScreenCovers?> { null }

@Composable
internal fun rememberScreenCovers(): ScreenCovers = remember { ScreenCovers() }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BehindCovers(covers: ScreenCovers, television: Boolean = false, content: @Composable () -> Unit) {
    val page = remember { FocusRequester() }
    var pageHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(covers, television) {
        snapshotFlow { covers.left.takeUnless { covers.covered } }.filterNotNull().collect { left ->
            covers.returned()
            if (covers.focusBesides) return@collect
            if (!left.returnFocus() && television && !pageHasFocus) page.requestFocus()
        }
    }
    val keyboardStaysClosed = remember(covers) {
        PlatformTextInputInterceptor { request, next ->
            snapshotFlow { covers.covered }.collectLatest { covered -> if (!covered) next.startInputMethod(request) }
            awaitCancellation()
        }
    }
    InterceptPlatformTextInput(keyboardStaysClosed) {
        Box(Modifier.fillMaxSize().then(CoveredPageElement(covers)).focusRequester(page).onFocusChanged { pageHasFocus = it.hasFocus }
            .focusProperties { onEnter = { if (covers.covered) cancelFocusChange() } }.focusGroup()) { content() }
    }
}

@Composable
internal fun CoversScreen() {
    WindowInUse()
    val covers = LocalScreenCovers.current ?: return
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    DisposableEffect(covers) {
        // Raised first: Android gives a cleared window its focus back at once, and that must not reach the page.
        covers.raise()
        // Unforced first: only then does a row remember the card it was on.
        focus.clearFocus()
        focus.clearFocus(force = true)
        keyboard?.hide()
        onDispose(covers::lower)
    }
}

internal fun Modifier.getsFocusBack(): Modifier = this then FocusReturnElement

// On touch a field that gets the focus back opens its keyboard.
@Composable
internal fun Modifier.fieldGetsFocusBack(): Modifier = if (LocalPointerHover.current) getsFocusBack() else this

private data object FocusReturnElement : ModifierNodeElement<FocusReturnNode>() {
    override fun create() = FocusReturnNode()
    override fun update(node: FocusReturnNode) = Unit
    override fun InspectorInfo.inspectableProperties() { name = "getsFocusBack" }
}

internal class FocusReturnNode : Modifier.Node(), FocusEventModifierNode, FocusRequesterModifierNode {
    private var focused = false
    private val pages = mutableListOf<ScreenCovers>()

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused == focused) return
        if (!focusState.isFocused) return lost()
        focused = true
        traverseAncestors(CoveredPageNode) { page -> pages += (page as CoveredPageNode).covers; true }
        pages.forEach { it.focusChanged(this, true) }
    }

    override fun onDetach() = lost()

    private fun lost() {
        focused = false
        pages.forEach { it.focusChanged(this, false) }
        pages.clear()
    }

    fun takeFocus(): Boolean {
        if (!isAttached) return false
        // A group may send its first arrival to another control; once inside, the second request reaches this one.
        repeat(2) { if (!focused) requestFocus() }
        return focused
    }
}

private data class CoveredPageElement(val covers: ScreenCovers) : ModifierNodeElement<CoveredPageNode>() {
    override fun create() = CoveredPageNode(covers)
    override fun update(node: CoveredPageNode) { node.covers = covers }
    override fun InspectorInfo.inspectableProperties() { name = "coveredPage" }
}

private class CoveredPageNode(var covers: ScreenCovers) : Modifier.Node(), TraversableNode {
    override val traverseKey: Any get() = CoveredPageNode

    companion object
}
