package org.viptv.app.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.FocusRequester
import org.viptv.app.state.Screen

internal class TvBannerFocus {
    val requester = FocusRequester()
    val focused = mutableStateOf(false)
}

internal val LocalTvBannerFocus = compositionLocalOf<TvBannerFocus?> { null }

internal fun backendBannerScreen(screen: Screen): Boolean = screen !in setOf(
    Screen.Connect, Screen.RecoveryCodes, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit, Screen.Player)
