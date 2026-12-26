package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.player.CaptionText
import org.viptv.app.player.captionLook

@Composable
internal fun SubtitleStylePreview(value: ProfilePreferences, modifier: Modifier = Modifier.fillMaxWidth(), size: TextUnit = 18.sp,
    rest: Dp = 16.dp, corner: Dp = 14.dp, padding: Dp = 6.dp, compactHeight: Dp? = null) {
    val look = captionLook(value).drawn()
    val frame = if (compactHeight == null) Modifier.aspectRatio(16f / 9) else Modifier.height(compactHeight)
    BoxWithConstraints(modifier.then(frame).clip(RoundedCornerShape(corner))
        .background(Brush.verticalGradient(listOf(Color(0xFF777781), Color(0xFF373741))))) {
        CaptionText("This is how your subtitles look.", look, size * look.scale,
            Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = rest + maxHeight * look.lift),
            PaddingValues(horizontal = padding, vertical = padding / 3), fontWeight = FontWeight.SemiBold)
    }
}
