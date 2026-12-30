package org.viptv.app.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal actual fun rememberRefreshMotion(): PullToRefreshState = rememberMaterialRefreshMotion()
