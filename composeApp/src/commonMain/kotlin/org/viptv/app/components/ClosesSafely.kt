package org.viptv.app.components

import androidx.compose.runtime.Composable

@Composable
internal expect fun ClosesSafely(window: @Composable () -> Unit)
