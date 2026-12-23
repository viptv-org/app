package org.viptv.app.components

import androidx.compose.runtime.Composable

@Composable
internal expect fun SecureWindow(secure: Boolean = true, dialog: Boolean = false, readable: Boolean = false)