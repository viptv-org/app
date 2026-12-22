package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.PopupProperties

internal actual val EdgeToEdgeDrawerProperties = PopupProperties(focusable = true, dismissOnBackPress = false, clippingEnabled = false)

@Composable
internal actual fun FillDrawerWindow() {}
