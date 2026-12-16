package org.viptv.app.components

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

@Composable
internal fun TvCardName(title: String, focus: State<Boolean>, scale: Float, modifier: Modifier = Modifier,
    meta: (@Composable RowScope.() -> Unit)? = null) {
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = (24 * scale).sp, lineHeight = (29 * scale).sp, fontWeight = FontWeight.SemiBold))
    val color = remember(focus) { ColorProducer { if (focus.value) Palette.text else Palette.body } }
    val marquee = focus.value && !LocalReducedMotion.current
    val metaRow = meta?.takeIf { LocalDensity.current.fontScale <= 1.3f }
    Box(modifier.fillMaxWidth().heightIn(min = 76.dp * scale)) {
        Column(Modifier.padding(top = 14.dp * scale), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
            BasicText(title, Modifier.fillMaxWidth().allowsTruncation("media title under fixed-width TV card")
                .then(if (marquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200) else Modifier),
                style = style, overflow = TextOverflow.Ellipsis, maxLines = 1, color = color)
            metaRow?.let { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp * scale), content = it) }
        }
    }
}
