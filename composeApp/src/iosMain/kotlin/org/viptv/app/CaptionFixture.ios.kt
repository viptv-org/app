package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.flow.emptyFlow
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.CAPTION_NO_BOX
import org.viptv.app.player.CaptionText
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerSurface
import org.viptv.app.player.captionBacking
import org.viptv.app.player.captionTextArgb
import org.viptv.app.theme.ViptvTheme
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIViewController

internal fun captionFixtureViewController(): UIViewController? {
    val env = NSProcessInfo.processInfo.environment
    val url = env["VIPTV_CAPTION_FIXTURE_URL"] as? String ?: return null
    val background = env["VIPTV_CAPTION_FIXTURE_BACKGROUND"] as? String ?: CAPTION_NO_BOX
    val textColor = env["VIPTV_CAPTION_FIXTURE_TEXT"] as? String ?: "#FFFFFF"
    val scale = (env["VIPTV_CAPTION_FIXTURE_SCALE"] as? String)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(.5f, 2f) ?: 1f
    val dark = env["VIPTV_CAPTION_FIXTURE_DARK"] == "1"
    return ComposeUIViewController {
        ViptvTheme(false) {
            CaptionFixtureScreen(url, background, textColor, scale, dark)
        }
    }
}

@Composable
private fun CaptionFixtureScreen(url: String, background: String, textColor: String, scale: Float, dark: Boolean) {
    val preferences = remember(background, textColor, scale) {
        ProfilePreferences(subtitle_font_scale = scale.toDouble(), subtitle_text_color = textColor, subtitle_background_color = background)
    }
    val input = remember(url, preferences) { PlaybackInput("caption-fixture", url, preferences = preferences) }
    val commands = remember { emptyFlow<PlayerCommand>() }
    val page = if (dark) Color(0xFF1C1F24) else Color.White
    Column(Modifier.fillMaxSize().background(page)) {
        Box(Modifier.weight(1f).fillMaxWidth().background(page)) {
            PlayerSurface(input, paused = false, fill = true, modifier = Modifier.fillMaxSize(), observe = {}, commands = commands)
        }
        Box(Modifier.height(1.dp).fillMaxWidth().background(Color(0xFF7F7F7F)))
        Box(Modifier.weight(1f).fillMaxWidth().background(page)) {
            CaptionText("Embedded WebVTT caption", captionBacking(background), Color(captionTextArgb(textColor)), (22 * scale).sp,
                Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 32.dp))
        }
    }
}
