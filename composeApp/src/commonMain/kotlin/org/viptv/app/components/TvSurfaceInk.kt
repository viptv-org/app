package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import org.viptv.app.theme.Palette

private val OnLightSecondary = Color(0xFF4A4945)
private val OnLightDanger = Color(0xFFB42318)
private val OnLightWash = Palette.background.copy(alpha = .12f)
private val DarkWash = Color.White.copy(alpha = .12f)
private val OnLightOffTrack = Color(0xFF4A4945)
private val DarkOffTrack = Color(0xFF494949)

@Immutable
internal data class TvSurfaceInk(val onLight: Boolean, val accentRest: Color, val enabled: Boolean = true) {
    val ink: Color get() = if (onLight) Palette.background else Palette.text
    val onInk: Color get() = if (onLight) Palette.text else Palette.background
    val body: Color get() = if (onLight) Palette.background else Palette.body
    val secondary: Color get() = if (onLight) OnLightSecondary else Palette.secondary
    val tertiary: Color get() = if (onLight) OnLightSecondary else Palette.tertiary
    val accent: Color get() = if (onLight) Palette.background else accentRest
    val danger: Color get() = danger(pending = false)
    val wash: Color get() = if (onLight) OnLightWash else DarkWash
    val offTrack: Color get() = if (onLight) OnLightOffTrack else DarkOffTrack
    fun danger(pending: Boolean): Color = when {
        !enabled && !pending -> ink
        onLight -> OnLightDanger
        else -> Palette.danger
    }
    fun pick(unfocused: Color, focused: Color = Palette.background): Color = if (onLight) focused else unfocused
}

internal val LocalTvSurfaceInk = staticCompositionLocalOf { TvSurfaceInk(false, Color(0xFFD4D4D8)) }

@Composable
internal fun tvSurfaceInk(): TvSurfaceInk = LocalTvSurfaceInk.current

@Composable
internal fun ProvideTvSurface(onLight: Boolean, enabled: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTvSurfaceInk provides TvSurfaceInk(onLight, Palette.accent, enabled), content = content)
}
