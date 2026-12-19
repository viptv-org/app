package org.viptv.app.features.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

internal const val TV_DETAIL_SECTION_HEADER = 154

@Composable
internal fun TvDetailTitleText(title: String, scale: Float, modifier: Modifier = Modifier) {
    Text(title, modifier, color = Palette.text, fontSize = (36 * scale).sp, lineHeight = (44 * scale).sp,
        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun TvDetailSectionHeader(title: String, scale: Float) {
    Box(Modifier.fillMaxWidth().height(TV_DETAIL_SECTION_HEADER.dp * scale)
        .padding(start = 96.dp * scale, end = 96.dp * scale, top = 56.dp * scale)) {
        TvDetailTitleText(title, scale)
    }
}
