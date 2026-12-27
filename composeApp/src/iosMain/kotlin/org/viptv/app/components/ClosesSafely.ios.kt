package org.viptv.app.components

import androidx.compose.runtime.Composable

@Composable
internal actual fun ClosesSafely(window: @Composable () -> Unit) = window()
