package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.window
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.Color
import org.viptv.app.preview.UiPreview
import org.viptv.app.preview.PlaybackQa
import org.viptv.app.state.DeviceApprovalController
import org.viptv.app.state.Screen
import org.viptv.app.state.SourceMemory
import org.viptv.app.features.entry.DeviceApprovalPage
import org.viptv.app.connection.deviceApprovalAppIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import org.viptv.app.components.BrowserDomTextHost
import org.viptv.app.components.LocalDomTextHost
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    SourceMemory.useDeviceStorage()
    val preview = window.location.hash.startsWith("#ui-preview")
    val previewParts = window.location.hash.removePrefix("#").split("/")
    val screen = runCatching { Screen.valueOf(previewParts.getOrNull(1) ?: "Home") }.getOrDefault(Screen.Home)
    val variant = previewParts.getOrNull(2) ?: "Movie"
    ComposeViewport(document.getElementById("viptv-ui-layer") as HTMLElement) {
        val firstFrame = remember { BrowserFirstFrame() }
        Box(Modifier.fillMaxSize().drawWithContent { drawContent(); firstFrame.drawn() }) {
            CompositionLocalProvider(LocalDomTextHost provides BrowserDomTextHost) {
                when {
                    window.location.hash == "#playback-qa" -> PlaybackQa(canvasColor = Color.Transparent)
                    preview -> { org.viptv.app.images.ConfigureImageLoading(); UiPreview(initialScreen = screen, browser = true, tvDetailVariant = variant) }
                    window.location.pathname.trimEnd('/').endsWith("/device") -> DeviceApprovalRoute()
                    else -> BrowserApp()
                }
            }
        }
    }
}

private class BrowserFirstFrame {
    private var sent = false

    fun drawn() {
        if (sent) return
        sent = true
        window.dispatchEvent(Event("viptv-first-frame"))
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DeviceApprovalRoute() {
    val scope = rememberCoroutineScope()
    val controller = remember { DeviceApprovalController(scope) }
    DisposableEffect(controller) { onDispose { controller.reset() } }
    ViptvTheme(television = false, pointer = true) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Palette.background)) {
            val compact = maxWidth < 640.dp
            val initialCode = remember { window.location.search.removePrefix("?").split("&")
                .firstNotNullOfOrNull { it.split("=", limit = 2).takeIf { parts -> parts.size == 2 && parts[0] == "code" } }
                ?.let { parts -> parts[1] } ?: "" }
            val openApp: ((String) -> Unit)? = if (window.navigator.userAgent.contains("Android") &&
                deviceApprovalAppIntent(window.location.origin, initialCode) != null) {
                { code -> deviceApprovalAppIntent(window.location.origin, code)?.let { window.location.assign(it) } }
            } else null
            val create = remember { window.location.search.removePrefix("?").split("&").any { it == "create=1" } }
            DeviceApprovalPage(compact, controller, initialCode, openApp, create = create)
        }
    }
}
