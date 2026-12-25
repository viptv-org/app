package org.viptv.app.cast

import org.viptv.app.components.CardPicture
import org.viptv.app.components.ImageWithFallback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import org.viptv.app.components.Button
import org.viptv.app.components.CoversScreen
import org.viptv.app.components.FittedPair
import org.viptv.app.components.NoticeText
import org.viptv.app.components.PairFit
import org.viptv.app.components.PictureFrame
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.rememberTextFit
import org.viptv.app.components.shrinkingPadding
import org.viptv.app.features.player.PlaybackSkipIcon
import org.viptv.app.features.player.PlaybackSlider
import org.viptv.app.features.player.PlaybackTimeline
import org.viptv.app.theme.Palette

private val CastMiniArt = 48.dp
private val CastMiniAction = 44.dp
private val CastMiniGap = 12.dp
private val CastMiniEdge = 8.dp
private val CastMiniTextEdge = 4.dp

@Composable
private fun castMiniFit(): PairFit {
    val maxLines = if (LocalDensity.current.fontScale > 1f) 2 else 1
    val title = rememberTextFit(TextStyle(color = LocalContentColor.current, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold), maxLines)
    val line = rememberTextFit(TextStyle(color = Palette.secondary, fontSize = 13.sp, lineHeight = 18.sp), maxLines)
    return remember(title, line) { PairFit(title, line) }
}

// Pages reserve this in the frame the player arrives, before it has been measured.
@Composable
internal fun castMiniHeight(session: CastSession, width: Dp): Dp {
    val fit = castMiniFit()
    val density = LocalDensity.current
    return remember(session.target.heading, session.castingLine, width, density, fit) { with(density) {
        val room = Constraints(maxWidth = (width.roundToPx() - 4 * CastMiniGap.roundToPx() - CastMiniArt.roundToPx() - CastMiniAction.roundToPx()).coerceAtLeast(0))
        val lines = fit.fitted(session.target.heading, session.castingLine, room).sumOf { it.size.height }
        (maxOf(CastMiniArt.roundToPx(), lines + 2 * CastMiniTextEdge.roundToPx()) + 2 * CastMiniEdge.roundToPx()).toDp()
    } }
}

@Composable
internal fun OnTvLabel(modifier: Modifier = Modifier) {
    Text("On TV", modifier, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, color = Palette.accent, maxLines = 1)
}

@Composable
internal fun CastArt(target: CastTarget, size: Dp, radius: Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(radius)).background(Palette.raised), contentAlignment = Alignment.Center) {
        val initial: @Composable BoxScope.() -> Unit = {
            Text(target.card.title.take(1).uppercase(), Modifier.align(Alignment.Center), fontSize = (size.value / 2.4f).sp,
                fontWeight = FontWeight.Bold, color = Palette.secondary)
        }
        if (target.live) ImageWithFallback(target.art, null, Modifier.fillMaxSize(), Modifier.fillMaxSize().padding(size / 8), fallback = initial)
        else CardPicture(target.card, null, frame = PictureFrame.Backdrop, plate = initial)
    }
}

@Composable
internal fun CastMiniController(session: CastSession, controller: CastController, modifier: Modifier = Modifier) {
    val accent = Palette.accent
    Box(modifier.fillMaxWidth().background(Palette.raised)
        .pointerClickable(onClickLabel = "Open the cast controller", hover = null) { controller.expand() }) {
        val duration = session.durationMillis
        if (!session.target.live && duration != null && duration > 0) {
            val fraction = ((session.positionMillis ?: 0).toFloat() / duration).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth(fraction).height(2.dp).background(accent).align(Alignment.TopStart))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = CastMiniGap, vertical = CastMiniEdge), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CastMiniGap)) {
            CastArt(session.target, CastMiniArt, 8.dp)
            FittedPair(session.target.heading, session.castingLine, castMiniFit(), Modifier.weight(1f).padding(vertical = CastMiniTextEdge))
            when {
                session.phase == CastPhase.Disconnected -> RoundAction(Lucide.Smartphone, "Play here", CastMiniAction, null, Palette.text) { controller.playHere() }
                session.target.live -> RoundSlot("Stop", CastMiniAction, null, { controller.stop() }) { StopGlyph(16.dp, Palette.text) }
                else -> RoundAction(if (session.playing) Lucide.Pause else Lucide.Play, if (session.playing) "Pause" else "Play", CastMiniAction, null, Palette.text) { controller.togglePlaying() }
            }
        }
    }
}

@Composable
private fun RoundAction(icon: ImageVector, label: String, size: Dp, fill: Color?, tint: Color, glyph: Dp = size * 0.42f, action: () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).then(if (fill != null) Modifier.background(fill) else Modifier)
        .pointerClickable(role = Role.Button, shape = CircleShape, onClick = action).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(glyph), tint = tint)
    }
}

@Composable
private fun RoundSlot(label: String, size: Dp, fill: Color?, action: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).then(if (fill != null) Modifier.background(fill) else Modifier)
        .pointerClickable(role = Role.Button, shape = CircleShape, onClick = action).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun StopGlyph(size: Dp, color: Color) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 6)).background(color))
}

private enum class CastSheet { Tracks, Channels }

@Composable
internal fun CastExpandedController(session: CastSession, controller: CastController, pickChannel: (String) -> Unit, onTvChannel: String?) {
    CoversScreen()
    var sheet by remember { mutableStateOf<CastSheet?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.background)
        .pointerClickable(hover = null, onClick = {}).semantics { contentDescription = session.castingLine }) {
        val behind = Modifier.fillMaxSize().blur(40.dp)
        if (session.target.live) session.target.art?.let { AsyncImage(it, null, behind, contentScale = ContentScale.Crop, alpha = 0.4f) }
        else CardPicture(session.target.card, null, behind, PictureFrame.Backdrop, alpha = 0.4f)
        val wide = maxWidth >= 720.dp && maxWidth > maxHeight
        val artHeight = maxHeight * 0.45f
        val artWidth = (maxWidth - 48.dp).coerceAtMost(560.dp)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundAction(Lucide.ChevronDown, "Close", 44.dp, null, Palette.text) { controller.collapse() }
                Text(session.castingLine, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                CastButton(CastButtonStyle.Player)
            }
            if (wide) Row(Modifier.weight(1f).widthIn(max = 1200.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 40.dp), horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { ExpandedArt(session.target, artHeight * 16f / 9f) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    ExpandedControls(session, controller) { sheet = it }
                }
            } else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(24.dp)) {
                ExpandedArt(session.target, artWidth)
                ExpandedControls(session, controller) { sheet = it }
            }
        }
        when (sheet) {
            CastSheet.Tracks -> CastSheetPanel("Audio & subtitles", { sheet = null }) { TrackList(session, controller) }
            CastSheet.Channels -> CastSheetPanel("Channels", { sheet = null }) {
                ChannelList(session, onTvChannel) { channel -> sheet = null; pickChannel(channel) }
            }
            null -> {}
        }
    }
}

@Composable
private fun ExpandedArt(target: CastTarget, width: Dp) {
    if (target.live) CastArt(target, 160.dp, 24.dp)
    else Box(Modifier.width(width).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)).background(Palette.raised)) {
        CardPicture(target.card, null)
    }
}

@Composable
private fun ExpandedControls(session: CastSession, controller: CastController, open: (CastSheet) -> Unit) {
    val target = session.target
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(target.heading, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val programme = target.programme
        if (target.live && programme != null) {
            Text(programme.title, fontSize = 15.sp, lineHeight = 20.sp, color = Palette.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LinearProgressIndicator(progress = { programme.progress }, Modifier.width(96.dp).height(3.dp), color = Palette.text, trackColor = Palette.surface3)
                Text(programme.time, fontSize = 13.sp, color = Palette.secondary)
            }
        } else target.card.subtitle?.let { Text(it, fontSize = 15.sp, lineHeight = 20.sp, color = Palette.body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
    val failure = session.failure
    when {
        session.phase == CastPhase.Disconnected -> FailureActions(session.castingLine, "Play here" to controller::playHere, "Reconnect" to controller::reconnect)
        session.phase is CastPhase.OtherProfile -> FailureActions(session.castingLine, "Take over" to controller::takeOver, "Leave" to controller::leave)
        session.phase == CastPhase.ChannelFailed -> FailureActions(failure!!, "Try again" to controller::retry, "Next channel" to controller::nextChannel)
        session.phase == CastPhase.Unplayable -> FailureActions(failure!!, "Choose another source" to controller::chooseAnotherSource, "Play here" to controller::playHere)
        session.phase is CastPhase.Refused -> FailureActions(failure!!, "Try again" to controller::retry, "Play here" to controller::playHere)
        target.live -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            RoundAction(Lucide.ChevronDown, "Channel down", 64.dp, Palette.surface3, Palette.text) { controller.channelDown() }
            RoundSlot("Stop", 72.dp, Palette.accent, { controller.stop() }) { StopGlyph(22.dp, Palette.background) }
            RoundAction(Lucide.ChevronUp, "Channel up", 64.dp, Palette.surface3, Palette.text) { controller.channelUp() }
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                RoundSlot("Back 10 seconds", 64.dp, null, { controller.seekBy(-10_000) }) { PlaybackSkipIcon(false, 30.dp) }
                RoundAction(if (session.playing) Lucide.Pause else Lucide.Play, if (session.playing) "Pause" else "Play", 72.dp, Palette.accent, Palette.background, glyph = 28.dp) { controller.togglePlaying() }
                RoundSlot("Forward 10 seconds", 64.dp, null, { controller.seekBy(10_000) }) { PlaybackSkipIcon(true, 30.dp) }
            }
            CastTimeline(session, controller)
        }
    }
    if (session.phase == CastPhase.Disconnected || session.phase is CastPhase.OtherProfile) return
    VolumeRow(session, controller)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ToolButton(Lucide.Captions, "Audio & subtitles") { open(CastSheet.Tracks) }
        if (target.live) ToolButton(Lucide.List, "Channels") { open(CastSheet.Channels) }
        ToolButton(Lucide.Layers, "Streams") { controller.chooseAnotherSource() }
        ToolButton(Lucide.Smartphone, "Play here") { controller.playHere() }
    }
}

@Composable
private fun RowScope.ToolButton(icon: ImageVector, label: String, action: () -> Unit) {
    Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).pointerClickable(role = Role.Button, shape = RoundedCornerShape(12.dp), onClick = action)
        .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(Palette.surface3), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp))
        }
        Text(label, fontSize = 12.sp, lineHeight = 16.sp, color = Palette.body, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
private fun FailureActions(message: String, first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(message, fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(first.second, Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(Palette.accent, Palette.background)) { Text(first.first, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            Button(second.second, Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(Palette.surface3, Palette.text)) { Text(second.first, fontWeight = FontWeight.SemiBold, maxLines = 1) }
        }
    }
}

@Composable
private fun CastTimeline(session: CastSession, controller: CastController) {
    PlaybackTimeline(session.positionMillis ?: 0, session.durationMillis, controller::seekTo, remaining = true)
}

@Composable
private fun VolumeRow(session: CastSession, controller: CastController) {
    Row(Modifier.fillMaxWidth().semantics { contentDescription = "Volume" }, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RoundAction(if (session.muted || session.volume == 0f) Lucide.VolumeX else Lucide.Volume2, "Mute or unmute", 44.dp, null, Palette.text) { controller.toggleMuted() }
        PlaybackSlider(if (session.muted) 0f else session.volume, controller::volume, Modifier.weight(1f), accent = Palette.text, label = "Volume")
    }
}

@Composable
private fun CastSheetPanel(title: String, close: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).closesOnBack(close = close).pointerClickable(hover = null, onClickLabel = "Close", onClick = close),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().fillMaxHeight(0.7f)
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(Palette.dialog)
            .pointerClickable(hover = null, onClick = {}).windowInsetsPadding(WindowInsets.navigationBars).padding(vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                RoundAction(Lucide.X, "Close", 44.dp, null, Palette.text, action = close)
            }
            content()
        }
    }
}

@Composable
private fun TrackList(session: CastSession, controller: CastController) {
    if (session.tracks.isEmpty()) {
        Text("This stream has one audio track and no subtitles.", Modifier.padding(20.dp), color = Palette.secondary, fontSize = 14.sp)
        return
    }
    LazyColumn {
        listOf("Audio" to session.tracks.filter { !it.text }, "Subtitles" to session.tracks.filter { it.text }).forEach { (heading, tracks) ->
            if (tracks.isEmpty()) return@forEach
            item(heading) { Text(heading, Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Palette.secondary) }
            items(tracks, key = { "${heading}-${it.id}" }) { track ->
                Row(Modifier.fillMaxWidth().pointerClickable(enabled = !track.image, onClick = { controller.selectTrack(track) })
                    .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track.label, fontSize = 15.sp, color = if (track.image) Palette.tertiary else Palette.text)
                        if (track.image) Text("Not available while casting", fontSize = 12.sp, color = Palette.tertiary)
                    }
                    if (track.active) Icon(Lucide.Check, null, Modifier.size(20.dp), tint = Palette.accent)
                }
            }
        }
    }
}

@Composable
private fun ChannelList(session: CastSession, onTvChannel: String?, pick: (String) -> Unit) {
    LazyColumn {
        items(session.channels, key = { it.channelId ?: it.card.identity.id }) { channel ->
            Row(Modifier.fillMaxWidth().pointerClickable { channel.channelId?.let(pick) }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CastArt(channel, 40.dp, 8.dp)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(channel.heading, Modifier.weight(1f, fill = false), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (channel.channelId == onTvChannel) OnTvLabel()
                    }
                    channel.programme?.let { Text(it.title, fontSize = 13.sp, color = Palette.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

@Composable
internal fun CastNoticeToast(text: String, modifier: Modifier = Modifier) {
    Box(modifier.testTag("cast-notice-toast").clip(RoundedCornerShape(14.dp)).background(Palette.surface3)
        .padding(horizontal = 16.dp).shrinkingPadding(most = 14.dp, least = 2.dp)) {
        NoticeText(text, color = Palette.text, fontWeight = FontWeight.SemiBold)
    }
}
