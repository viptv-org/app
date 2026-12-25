package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.CaptionText
import org.viptv.app.player.captionLook
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette

/** The profile's subtitle look on a still, [size] being its text at Medium and [rest] its place at Bottom. */
@Composable
internal fun SubtitleStylePreview(value: ProfilePreferences, modifier: Modifier = Modifier.fillMaxWidth(), size: TextUnit = 18.sp,
    rest: Dp = 16.dp, corner: Dp = 14.dp, padding: Dp = 6.dp) {
    val look = captionLook(value).drawn()
    BoxWithConstraints(modifier.aspectRatio(16f / 9).clip(RoundedCornerShape(corner)).background(Palette.surface)) {
        AsyncImage(Res.getUri("files/entry/subtitle-preview.jpg"), "Subtitle style preview", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        CaptionText("I didn’t hear you come in.", look, size * look.scale,
            Modifier.align(Alignment.BottomCenter).padding(bottom = rest + maxHeight * look.lift),
            PaddingValues(horizontal = padding, vertical = padding / 3), fontWeight = FontWeight.SemiBold)
    }
}
