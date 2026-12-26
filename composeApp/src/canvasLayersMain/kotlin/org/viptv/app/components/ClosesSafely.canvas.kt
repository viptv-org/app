@file:OptIn(InternalComposeUiApi::class)
@file:Suppress("INVISIBLE_REFERENCE")

package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.scene.ComposeSceneLayer
import androidx.compose.ui.scene.LocalComposeSceneContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal actual fun ClosesSafely(window: @Composable () -> Unit) {
    val scene = LocalComposeSceneContext.current
    val safe = remember(scene) { scene as? SafeScene ?: scene?.let(::SafeScene) }
    CompositionLocalProvider(LocalComposeSceneContext provides safe, content = window)
}

private class SafeScene(private val scene: ComposeSceneContext) : ComposeSceneContext by scene {
    override fun createLayer(density: Density, layoutDirection: LayoutDirection, focusable: Boolean, consumePointerInputOutside: Boolean): ComposeSceneLayer =
        SafeLayer(scene.createLayer(density, layoutDirection, focusable, consumePointerInputOutside))
}

// Compose measures the page and every open layer in one pass and throws on a layer closed during it, so a layer is emptied at once and closed in the next frame.
private class SafeLayer(private val layer: ComposeSceneLayer) : ComposeSceneLayer by layer {
    private var shownIn: CompositionContext? = null

    override fun setContent(parentCompositionContext: CompositionContext, content: @Composable () -> Unit) {
        layer.setContent(parentCompositionContext) {
            DisposableEffect(Unit) { onDispose { shownIn = null } }
            content()
        }
        shownIn = parentCompositionContext
    }

    override fun close() {
        val parent = shownIn ?: return layer.close()
        layer.focusable = false
        layer.consumePointerInputOutside = false
        layer.setKeyEventListener()
        layer.setOutsidePointerEventListener()
        layer.scrimColor = null
        layer.setContent(parent) {}
        layer.boundsInWindow = IntRect.Zero
        CoroutineScope(parent.effectCoroutineContext).launch {
            withFrameNanos {}
            layer.close()
        }
    }
}
