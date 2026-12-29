package org.viptv.app.components

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberCollectionFling(): FlingBehavior = ScrollableDefaults.flingBehavior()
