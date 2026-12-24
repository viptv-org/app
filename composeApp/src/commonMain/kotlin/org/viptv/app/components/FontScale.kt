package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The player overlay is a fixed band of 44 px controls over the picture: its own text stops growing at 1.3x.
internal const val PlayerTextScaleCap = 1.3f

// The TV hero title sits in a fixed 160 dp slot under the navbar: two 56 sp lines fill it at 1.4x.
internal const val TvHeroTitleScaleCap = 1.4f

@Composable
internal fun playerDensity(): Density = textScaleCapped(PlayerTextScaleCap)

@Composable
internal fun textScaleCapped(cap: Float): Density {
    val density = LocalDensity.current
    return if (density.fontScale <= cap) density else Density(density.density, cap)
}

// A rail or sidebar holding labels has to widen with the system font scale, or a single word breaks mid-word.
@Composable
internal fun textChromeWidth(base: Dp, cap: Float = 1.6f): Dp =
    base * LocalDensity.current.fontScale.coerceIn(1f, cap)

// A column that holds one short string (a time, a channel number) tracks the font scale exactly: nothing shares it, so it
// can take the width its text needs instead of splitting it.
@Composable
internal fun textColumnWidth(base: Dp): Dp = base * LocalDensity.current.fontScale

// Artwork beside a row's text gives up room as the font scale grows: the text still needs the width of one word.
@Composable
internal fun artworkBesideText(base: Dp, cap: Float = 1.6f): Dp =
    base / LocalDensity.current.fontScale.coerceIn(1f, cap)

internal val MinPaneBesideList = 360.dp

internal fun paneFitsBesideList(available: Dp, listWidth: Dp): Boolean =
    available - listWidth >= MinPaneBesideList
