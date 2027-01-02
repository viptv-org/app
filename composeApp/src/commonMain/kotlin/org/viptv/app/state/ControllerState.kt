package org.viptv.app.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import kotlinx.coroutines.flow.StateFlow

// collectAsState alone shows the last value of the previous flow for one frame when a window changes its controller.
@Composable
internal fun <T> StateFlow<T>.collectOwnState(): State<T> = key(this) { collectAsState() }
