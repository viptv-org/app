package org.viptv.app.features.live

import org.viptv.app.components.ImageWithFallback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.ClampedText
import org.viptv.app.components.AccessibleIconButton
import org.viptv.app.components.favouriteStarPainter
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.pageRow
import org.viptv.app.state.liveFavoriteTarget
import androidx.compose.ui.graphics.RectangleShape

@Composable
internal fun LiveChannelRow(channel: LiveChannel, now: Int?, watch: () -> Unit, favourite: (() -> Unit)?, modifier: Modifier = Modifier) {
    val program = channel.current(now)
    val next = channel.next(now)
    val mutations = LocalPendingMutation.current
    val target = liveFavoriteTarget(channel.id)
    val pending = mutations.isPending(target)
    Column {
        Row(modifier.pageRow().fillMaxWidth().pointerClickable(onClick = watch, shape = RectangleShape).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(Modifier.width(64.dp).height(48.dp), shape = RoundedCornerShape(10.dp), color = Palette.surface) {
                Column(Modifier.fillMaxSize().padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    val art = channel.card.landscape ?: channel.card.poster
                    ImageWithFallback(art, null, Modifier.weight(1f).fillMaxWidth()) {
                        liveChannelMonogram(channel.card.title)?.let {
                            Text(it, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1)
                        }
                    }
                    channel.number?.let { Text(it, fontSize = 10.sp, lineHeight = 14.sp, color = Palette.secondary) }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val onTv = org.viptv.app.cast.LocalCast.current?.state?.onTvChannel == channel.id
                val titleColor = if (channel.isOffline()) Palette.tertiary else Palette.text
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(program?.title ?: channel.card.subtitle ?: channel.name, Modifier.weight(1f, fill = false),
                        fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, color = titleColor)
                    if (onTv) org.viptv.app.cast.OnTvLabel()
                    LiveChannelMetaBadges(channel)
                }
                if (program != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(progress = { liveProgress(program, now) }, modifier = Modifier.width(54.dp).height(3.dp),
                        color = Palette.text, trackColor = Palette.raised)
                    Text("${liveTime(program.start)}–${liveTime(program.end)}", fontSize = 11.sp, lineHeight = 14.sp, color = Palette.secondary)
                }
                next?.let { ClampedText("Next: ${it.title} ${liveTime(it.start)}", fontSize = 11.sp, lineHeight = 15.sp, color = Palette.secondary, maxLines = 1) }
            }
            favourite?.let { save -> AccessibleIconButton(favouriteStarPainter(channel.favorite), favouriteActionLabel(channel.favorite), save,
                enabled = !pending, iconSize = 18.dp, tint = if (channel.favorite) Palette.accent else Palette.secondary, wash = null, pending = pending) }
        }
        MutationFailure(target, Modifier.padding(start = 76.dp, bottom = 8.dp))
        HorizontalDivider(color = Palette.raised)
    }
}

@Composable
internal fun LiveChannelMetaBadges(channel: LiveChannel, modifier: Modifier = Modifier) {
    if (!channel.hasMetaBadges()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        channel.qualityLabel?.takeIf { it.isNotBlank() }?.let { quality ->
            LiveMetaPill(quality, fill = Palette.raised, ink = Palette.body)
        }
        channel.sourceCountLabel()?.let { count ->
            LiveMetaPill(count, fill = Palette.surface3, ink = Palette.secondary)
        }
        if (channel.isOffline()) {
            LiveMetaPill("Offline", fill = Palette.danger.copy(alpha = 0.14f), ink = Palette.danger.copy(alpha = 0.85f))
        }
    }
}

@Composable
internal fun LiveMetaPill(label: String, fill: Color, ink: Color, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier.clip(RoundedCornerShape(6.dp)).background(fill).padding(horizontal = 6.dp, vertical = 2.dp),
        fontSize = LocalLiveGuideType.current.meta,
        lineHeight = LocalLiveGuideType.current.metaLine,
        fontWeight = FontWeight.SemiBold,
        color = ink,
        maxLines = 1,
    )
}
