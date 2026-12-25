@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package org.viptv.app.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot

internal class TvTitledScrollState : BringIntoViewResponder {
    private var page: LayoutCoordinates? = null
    private var room = 0
    private val controls = mutableMapOf<Any, LayoutCoordinates>()

    val viewport: Modifier = Modifier.onSizeChanged { room = it.height }
    val content: Modifier = Modifier.onPlaced { page = it }.bringIntoViewResponder(this)

    fun place(control: Any, coordinates: LayoutCoordinates) { controls[control] = coordinates }

    fun remove(control: Any) { controls -= control }

    override fun calculateRectForParent(localRect: Rect): Rect {
        val top = page?.takeIf { it.isAttached }?.positionInRoot()?.y ?: return localRect
        val first = controls.values.filter { it.isAttached }.minOfOrNull { it.positionInRoot().y } ?: return localRect
        return if (top + localRect.top <= first + 1f && localRect.bottom <= room) localRect.copy(top = 0f) else localRect
    }

    override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
}

internal val LocalTvTitledScroll = compositionLocalOf<TvTitledScrollState?> { null }

@Composable
internal fun TvTitledScroll(modifier: Modifier = Modifier, verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit) {
    val state = remember { TvTitledScrollState() }
    CompositionLocalProvider(LocalTvTitledScroll provides state) {
        TvFocusScroll { Column(modifier.then(state.viewport).tvVerticalScroll().then(state.content), verticalArrangement, content = content) }
    }
}
