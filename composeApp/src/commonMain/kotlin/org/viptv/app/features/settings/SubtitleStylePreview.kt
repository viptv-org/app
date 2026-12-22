package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.CaptionText
import org.viptv.app.player.captionBacking
import org.viptv.app.player.captionTextArgb
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette

@Composable
internal fun SubtitleStylePreview(value: ProfilePreferences, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(14.dp)).background(Palette.surface)) {
        AsyncImage(Res.getUri("files/entry/subtitle-preview.jpg"), "Subtitle style preview", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        CaptionText("I didn’t hear you come in.", captionBacking(value.subtitle_background_color),
            Color(captionTextArgb(value.subtitle_text_color)), (18 * value.subtitle_font_scale).sp,
            Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), fontWeight = FontWeight.SemiBold)
    }
}