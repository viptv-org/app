package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import org.viptv.app.theme.Palette

@Immutable
internal data class TvRowInk(val focused: Boolean, val fill: Color, val text: Color, val highlight: Color, val danger: Color) {
    val muted: Color get() = text.copy(alpha = .75f)
    val outline: Color get() = text.copy(alpha = .5f)
    fun badgeFill(tint: Color): Color = if (focused) Palette.background else tint.copy(alpha = .18f)
}

@Composable
internal fun tvRowInk(focused: Boolean): TvRowInk =
    if (focused) TvRowInk(true, Palette.text, Palette.background, Palette.text, Palette.background)
    else TvRowInk(false, Color(0xFF222222), Palette.text, Palette.accent, Palette.danger)
