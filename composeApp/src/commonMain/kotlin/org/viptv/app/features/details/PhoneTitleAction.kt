package org.viptv.app.features.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

private val PhoneTitleActionMinWidth = 76.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneTitleActionRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content)
}

@Composable
internal fun PhoneTitleAction(label: String, modifier: Modifier = Modifier, glyph: @Composable () -> Unit) {
    Column(modifier.widthIn(min = PhoneTitleActionMinWidth), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(44.dp).background(Color.White.copy(alpha = .08f), CircleShape), contentAlignment = Alignment.Center) {
            glyph()
        }
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Palette.body, maxLines = 1, softWrap = false)
    }
}
