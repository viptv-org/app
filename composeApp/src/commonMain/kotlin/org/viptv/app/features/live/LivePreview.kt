package org.viptv.app.features.live

import androidx.compose.ui.text.style.TextOverflow

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import org.viptv.app.components.tvFocusOutline
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import org.jetbrains.compose.resources.painterResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.ic_play_zip
import org.viptv.app.theme.Palette
import org.viptv.app.theme.Scrim
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.ClampedText
import org.viptv.app.components.FavouriteStar
import org.viptv.app.components.LiveBadge
import org.viptv.app.components.Button
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationSpinner
import org.viptv.app.format.providerText
import org.viptv.app.state.liveFavoriteTarget

@Composable
internal fun LivePreview(channel: LiveChannel, program: LiveProgram?, now: Int?, phone: Boolean, watch: () -> Unit, favourite: (() -> Unit)?, guide: (() -> Unit)? = null, chooseSources: (() -> Unit)? = null,
    tile: (@Composable (Modifier) -> Unit)? = null, focus: LivePanelFocus? = null) {
    val programArt = program?.artwork
    val logoArt = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
    val art = programArt ?: logoArt
    val mutations = LocalPendingMutation.current
    val favoriteTarget = liveFavoriteTarget(channel.id)
    val favoritePending = mutations.isPending(favoriteTarget)
    if (phone) {
        Box(Modifier.fillMaxWidth().heightIn(min = 196.dp).pointerClickable(onClick = watch).clip(RoundedCornerShape(12.dp)).background(Palette.surface)) {
            if (programArt != null) AsyncImage(programArt, channel.name, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
            else if (logoArt != null) AsyncImage(logoArt, channel.name, Modifier.align(Alignment.TopEnd).padding(16.dp).size(112.dp, 64.dp), contentScale = ContentScale.Fit)
            Box(Modifier.matchParentSize().background(Scrim.phoneLivePreview))
            Column(Modifier.fillMaxWidth().heightIn(min = 196.dp)
                .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            if (program == null || liveFraming(program, now) == LiveFraming.OnAir) LiveBadge() else Spacer(Modifier.height(19.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(listOfNotNull(channel.number, channel.name).joinToString(" · "), Modifier.weight(1f, fill = false),
                        fontSize = 12.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LiveChannelMetaBadges(channel)
                }
                (program?.title ?: channel.card.subtitle)?.let {
                    Text(it, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                val status = program?.let { liveStatus(it, now) }
                if (program != null && status != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (liveFraming(program, now) == LiveFraming.OnAir) LinearProgressIndicator(progress = { liveProgress(program, now) },
                        modifier = Modifier.width(90.dp).height(3.dp), color = Palette.text, trackColor = Palette.raised)
                    Text(status, fontSize = 11.sp, color = Palette.secondary)
                }
            }
            }
        }
    } else BoxWithConstraints(Modifier.fillMaxWidth()) {
    val type = LocalLiveGuideType.current
    val imageWidth = (maxWidth * 0.28f).coerceIn(200.dp, 320.dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
        val tileFrame = Modifier.width(imageWidth).aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp))
        if (tile != null) {
            tile(Modifier.panelAction(focus).then(tileFrame))
        } else if (programArt != null) {
            AsyncImage(programArt, channel.name, Modifier.width(imageWidth).aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        } else {
            Box(
                Modifier.width(imageWidth).aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp)).background(Palette.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (logoArt != null) {
                    AsyncImage(logoArt, channel.name, Modifier.fillMaxSize().padding(24.dp), contentScale = ContentScale.Fit)
                } else {
                    Text(
                        liveChannelMonogram(channel.card.title) ?: "TV",
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = Palette.secondary,
                        maxLines = 1,
                    )
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(listOfNotNull(channel.number, channel.name).joinToString(" · "), Modifier.weight(1f, fill = false),
                    fontSize = type.panelChannel, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LiveChannelMetaBadges(channel)
            }
            (program?.title ?: channel.card.subtitle)?.let {
                Text(it, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            program?.let {
                Text("${liveTime(it.start)} – ${liveTime(it.end, period = true)}${liveRangeStatus(it, now)}", fontSize = type.panelBody, color = Palette.body)
                it.description.providerText()?.let { description -> ClampedText(description, fontSize = type.panelBody, color = Palette.body, maxLines = 2) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(watch, Modifier.panelAction(focus, focus?.watch).heightIn(min = 40.dp), shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
                    Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("Watch", fontSize = type.action)
                }
                if (chooseSources != null && (channel.sourceCount ?: 0L) > 1L) {
                    Button(chooseSources, Modifier.panelAction(focus), shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)) {
                        Icon(Lucide.Layers, null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("Sources (${channel.sourceCount})", fontSize = type.action)
                    }
                }
                favourite?.let { save -> Button(save, Modifier.panelAction(focus), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)) {
                    if (favoritePending) MutationSpinner(16.dp, color = Palette.text)
                    else FavouriteStar(channel.favorite, 16.dp, Palette.text)
                    Spacer(Modifier.width(8.dp)); Text(if (favoritePending) "Saving…" else favouriteActionLabel(channel.favorite), fontSize = type.action)
                } }
                if (guide != null) Button(guide, Modifier.panelAction(focus), shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)) {
                    Icon(Lucide.LayoutGrid, null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("Full guide", fontSize = type.action)
                }
            }
            MutationFailure(favoriteTarget)
        }
    }
    }
}


internal class LivePanelFocus(val watch: FocusRequester, val up: FocusRequester?, val down: FocusRequester?)

@Composable
private fun Modifier.panelAction(focus: LivePanelFocus?, requester: FocusRequester? = null): Modifier {
    if (focus == null) return this
    var focused by remember { mutableStateOf(false) }
    return then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
        .focusProperties { focus.up?.let { up = it }; focus.down?.let { down = it } }
        .onFocusChanged { focused = it.isFocused }.tvFocusOutline(focused, 12.dp)
}
