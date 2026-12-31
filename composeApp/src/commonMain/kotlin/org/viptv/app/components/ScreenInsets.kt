package org.viptv.app.components

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

internal data class PhoneBars(val left: Dp, val right: Dp, val bottom: Dp)

internal val LocalPhoneBars = compositionLocalOf<PhoneBars?> { null }

internal val LocalBottomInset = compositionLocalOf { 0.dp }

internal val LocalSystemBarInsets = staticCompositionLocalOf<WindowInsets?> { null }

@Composable
private fun systemBarInsets(): WindowInsets =
    LocalSystemBarInsets.current ?: WindowInsets.systemBars.union(WindowInsets.displayCutout)

// Phones draw to the window's bottom edge: pages clear it with LocalBottomClearance, chrome with LocalBottomInset.
@Composable
internal fun ScreenRoot(television: Boolean, touch: Boolean, fullBleed: Boolean, modifier: Modifier = Modifier,
    content: @Composable BoxWithConstraintsScope.() -> Unit) {
    if (!touch) {
        BoxWithConstraints(modifier.then(if (fullBleed) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing))) {
            CompositionLocalProvider(LocalWindowWidth provides constraints.maxWidth) { content() }
        }
        return
    }
    BoxWithConstraints(modifier) {
        val phone = phoneShell(maxWidth, maxHeight, television, touch)
        val system = systemBarInsets()
        val keyboard = keyboardInsets()
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val bars by remember(system, density, direction) { derivedStateOf { system.phoneBars(density, direction) } }
        val inset by remember(system, keyboard, density) { derivedStateOf {
            with(density) { (system.getBottom(this) - keyboard.getBottom(this)).coerceAtLeast(0).toDp() }
        } }
        val edgeToEdge = phone && !fullBleed
        val sides = if (phone) WindowInsetsSides.Horizontal + WindowInsetsSides.Top else WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical
        val padding = if (fullBleed) Modifier else Modifier.windowInsetsPadding(system.only(sides).union(keyboard))
        BoxWithConstraints(Modifier.fillMaxSize().then(padding)) {
            CompositionLocalProvider(LocalPhoneBars provides bars.takeIf { edgeToEdge },
                LocalBottomInset provides if (edgeToEdge) inset else 0.dp,
                LocalBottomClearance provides if (edgeToEdge) inset else 0.dp,
                LocalWindowWidth provides constraints.maxWidth) { content() }
        }
    }
}

private fun WindowInsets.phoneBars(density: Density, direction: LayoutDirection): PhoneBars = with(density) {
    PhoneBars(getLeft(this, direction).toDp(), getRight(this, direction).toDp(), getBottom(this).toDp())
}

internal class PageMargin(val page: Dp, val list: Dp)

// On an edge-to-edge phone the margin under a list belongs to its content, so the list still scrolls to the window's edge.
@Composable
internal fun pageBottomMargin(margin: Dp): PageMargin =
    if (LocalPhoneBars.current == null) PageMargin(margin, 0.dp) else PageMargin(0.dp, margin)

private object WindowOrigin : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
        IntOffset.Zero
}

internal expect val EdgeToEdgeDrawerProperties: PopupProperties

@Composable
internal expect fun FillDrawerWindow()

@Composable
internal fun DrawerPopup(dismiss: () -> Unit, content: @Composable () -> Unit) =
    DrawerPopup(dismiss, dismissOnKeyUp = false, content)

// Below API 30 a popup that covers the system bars gets no insets of its own, so the page's keyboard goes in with it.
@Composable
internal fun DrawerPopup(dismiss: () -> Unit, dismissOnKeyUp: Boolean, content: @Composable () -> Unit) {
    if (LocalPhoneBars.current == null) {
        InputPopup(onDismissRequest = dismiss, dismissOnKeyUp = dismissOnKeyUp, content = content)
        return
    }
    val keyboard = keyboardInsets()
    CompositionLocalProvider(LocalPageKeyboardInsets provides keyboard, LocalBottomInset provides 0.dp, LocalBottomClearance provides 0.dp) {
        InputPopup(WindowOrigin, onDismissRequest = dismiss, properties = EdgeToEdgeDrawerProperties, dismissOnKeyUp = dismissOnKeyUp) {
            FillDrawerWindow()
            content()
        }
    }
}

@Composable
internal fun drawerBottomInset(): Dp {
    val bars = LocalPhoneBars.current ?: return 0.dp
    val density = LocalDensity.current
    val keyboard = keyboardInsets()
    val inset by remember(bars, keyboard, density) { derivedStateOf {
        with(density) { (bars.bottom - keyboard.getBottom(this).toDp()).coerceAtLeast(0.dp) }
    } }
    return inset
}

@Composable
internal fun Modifier.drawerSides(): Modifier {
    val bars = LocalPhoneBars.current ?: return this
    return absolutePadding(left = bars.left, right = bars.right)
}
