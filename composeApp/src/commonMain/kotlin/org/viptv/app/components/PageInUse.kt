package org.viptv.app.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class PageInUse {
    private val holds = MutableStateFlow(0)
    val now: Boolean get() = holds.value > 0
    internal fun take() = holds.update { it + 1 }
    internal fun release() = holds.update { it - 1 }
}

internal val LocalPageInUse = staticCompositionLocalOf<PageInUse?> { null }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ReportsPageUse(page: PageInUse?, content: @Composable () -> Unit) {
    val typing = remember(page) {
        PlatformTextInputInterceptor { request, next ->
            page?.take()
            try { next.startInputMethod(request) } finally { page?.release() }
        }
    }
    CompositionLocalProvider(LocalPageInUse provides page) { InterceptPlatformTextInput(typing, content) }
}

@Composable
internal fun WindowInUse(open: Boolean = true) {
    val page = LocalPageInUse.current
    if (open && page != null) DisposableEffect(page) { page.take(); onDispose(page::release) }
}
