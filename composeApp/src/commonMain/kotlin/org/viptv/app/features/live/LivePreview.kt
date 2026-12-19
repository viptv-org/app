package org.viptv.app.features.live

import org.viptv.app.components.ImageWithFallback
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import org.viptv.app.state.liveFavoriteTarget

@Composable
internal fun LivePreview(channel: LiveChannel, program: LiveProgram?, now: Int?, phone: Boolean, watch: () -> Unit, favourite: (() -> Unit)?, guide: (() -> Unit)? = null, chooseSources: (() -> Unit)? = null,
    tile: (@Composable (Modifier) -> Unit)? = null, focus: LivePanelFocus? = null, layout: LivePanelLayout = LivePanelLayout.Wide) {
    val programArt = program?.artwork
    val logoArt = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
    val art = programArt ?: logoArt
    val mutations = LocalPendingMutation.current
    val favoriteTarget = liveFavoriteTarget(channel.id)
    val favoritePending = mutations.isPending(favoriteTarget)
    if (layout != LivePanelLayout.Wide) {
        LivePhonePanel(channel, program, now, layout, watch, favourite, guide, chooseSources, tile)
    } else if (phone) {
        Box(Modifier.fillMaxWidth().heightIn(min = 196.dp).pointerClickable(onClick = watch).clip(RoundedCornerShape(12.dp)).background(Palette.surface)) {
            ImageWithFallback(programArt, channel.name, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) {
                ImageWithFallback(logoArt, channel.name, Modifier.align(Alignment.TopEnd).padding(16.dp).size(112.dp, 64.dp)) {}
            }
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
        if (tile != null) tile(Modifier.panelAction(focus).then(tileFrame))
        else LivePanelArt(channel, programArt, logoArt, tileFrame, 24.dp, 28.sp)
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
                it.description?.ifBlank { null }?.let { description -> ClampedText(description, fontSize = type.panelBody, color = Palette.body, maxLines = 2) }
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

internal enum class LivePanelLayout { Wide, Stacked, Strip }

internal const val LiveNoGuide = "No programme guide for this channel"

@Composable
private fun LivePanelArt(channel: LiveChannel, programArt: String?, logoArt: String?, frame: Modifier, inset: androidx.compose.ui.unit.Dp, monogram: androidx.compose.ui.unit.TextUnit) {
    ImageWithFallback(programArt, channel.name, frame.background(Palette.surface), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) {
        ImageWithFallback(logoArt, channel.name, Modifier.fillMaxSize(), Modifier.fillMaxSize().padding(inset)) {
            Text(liveChannelMonogram(channel.card.title) ?: "TV", fontSize = monogram, fontWeight = FontWeight.Bold, color = Palette.secondary, maxLines = 1)
        }
    }
}

@Composable
private fun LivePhonePanel(channel: LiveChannel, program: LiveProgram?, now: Int?, layout: LivePanelLayout, watch: () -> Unit,
    favourite: (() -> Unit)?, guide: (() -> Unit)?, chooseSources: (() -> Unit)?, tile: (@Composable (Modifier) -> Unit)?) {
    val strip = layout == LivePanelLayout.Strip
    val logoArt = channel.card.logo ?: channel.card.landscape ?: channel.card.poster
    val favoriteTarget = liveFavoriteTarget(channel.id)
    val favoritePending = LocalPendingMutation.current.isPending(favoriteTarget)
    val frame = Modifier.width(if (strip) 80.dp else 132.dp).aspectRatio(16f / 9).clip(RoundedCornerShape(if (strip) 8.dp else 10.dp))
    val art: @Composable () -> Unit = { if (tile != null) tile(frame) else LivePanelArt(channel, program?.artwork, logoArt, frame, if (strip) 8.dp else 14.dp, if (strip) 13.sp else 18.sp) }
    val lines: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(listOfNotNull(channel.number, channel.name).joinToString(" · "), Modifier.weight(1f, fill = false),
                    fontSize = 12.sp, lineHeight = 16.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LiveChannelMetaBadges(channel)
            }
            val title = program?.title ?: channel.card.subtitle?.takeIf { it.isNotBlank() }
            Text(title ?: LiveNoGuide, fontSize = if (strip) 14.sp else 15.sp, lineHeight = if (strip) 18.sp else 20.sp, fontWeight = FontWeight.Bold,
                color = if (title == null) Palette.secondary else Palette.text, maxLines = if (strip) 1 else 2, overflow = TextOverflow.Ellipsis)
            program?.let { liveStatus(it, now) }?.let { status ->
                Text(if (liveFraming(program, now) == LiveFraming.OnAir) "${liveTime(program.start)} – ${liveTime(program.end, period = true)} · $status" else status,
                    fontSize = 12.sp, lineHeight = 16.sp, color = Palette.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    val actions: @Composable RowScope.() -> Unit = {
        val shape = RoundedCornerShape(12.dp)
        val raised = ButtonDefaults.buttonColors(containerColor = Palette.raised, contentColor = Palette.text)
        val pad = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        Button(watch, Modifier.heightIn(min = 40.dp), shape = shape, contentPadding = pad,
            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background)) {
            Icon(painterResource(Res.drawable.ic_play_zip), null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("Watch", fontSize = 14.sp)
        }
        if (guide != null) Button(guide, Modifier.heightIn(min = 40.dp), shape = shape, contentPadding = pad, colors = raised) {
            Icon(Lucide.LayoutGrid, null, Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("Full guide", fontSize = 14.sp)
        }
        favourite?.let { save ->
            val label = if (favoritePending) "Saving…" else favouriteActionLabel(channel.favorite)
            Button(save, Modifier.heightIn(min = 40.dp).semantics(mergeDescendants = true) { contentDescription = label }, shape = shape,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), colors = raised) {
                if (favoritePending) MutationSpinner(16.dp, color = Palette.text) else FavouriteStar(channel.favorite, 16.dp, if (channel.favorite) Palette.accent else Palette.text)
            }
        }
        if (chooseSources != null && (channel.sourceCount ?: 0L) > 1L) {
            val label = "Sources (${channel.sourceCount})"
            Button(chooseSources, Modifier.heightIn(min = 40.dp).semantics(mergeDescendants = true) { contentDescription = label }, shape = shape,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), colors = raised) {
                Icon(Lucide.Layers, null, Modifier.size(16.dp))
            }
        }
    }
    if (strip) Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            art(); lines(Modifier.weight(1f)); Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        MutationFailure(favoriteTarget)
    } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            art(); lines(Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        MutationFailure(favoriteTarget)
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
