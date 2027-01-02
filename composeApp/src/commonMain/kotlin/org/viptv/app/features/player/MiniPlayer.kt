package org.viptv.app.features.player

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.viptv.app.components.caption
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.features.live.liveBannerNow
import org.viptv.app.features.live.liveTimeAt
import org.viptv.app.player.CaptionLook
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveProgram

@Stable
interface MiniPlayer {
    val onTop: Boolean?
    val held: Boolean
    fun toggleOnTop()
    fun openPlayer()
    fun close()
    fun backToShow()
    fun ended()

    @Composable
    fun BoxScope.Grips()
}

internal enum class MiniControl { Play, Back, Forward, PreviousChannel, NextChannel, Mute, Volume, Time, Live, Subtitles, Favourite, OnTop }

internal enum class MiniSize { Small, Medium, Full }

internal fun miniSize(width: Dp): MiniSize = when {
    width < 340.dp -> MiniSize.Small
    width < 420.dp -> MiniSize.Medium
    else -> MiniSize.Full
}

internal data class MiniRow(val start: List<MiniControl>, val end: List<MiniControl>)

internal fun miniRow(size: MiniSize, live: Boolean, channels: Boolean = live, subtitles: Boolean = false, favourite: Boolean = false, onTop: Boolean = true): MiniRow {
    val small = size == MiniSize.Small
    val full = size == MiniSize.Full
    val start = buildList {
        add(MiniControl.Play)
        if (!live) { add(MiniControl.Back); add(MiniControl.Forward) }
        else if (channels) { add(MiniControl.PreviousChannel); add(MiniControl.NextChannel) }
        if (!small) add(MiniControl.Mute)
        if (full) { add(MiniControl.Volume); add(if (live) MiniControl.Live else MiniControl.Time) }
    }
    val end = buildList {
        if (small) add(MiniControl.Mute) else {
            if (!live && subtitles) add(MiniControl.Subtitles)
            if (live && favourite) add(MiniControl.Favourite)
            if (onTop) add(MiniControl.OnTop)
        }
    }
    return MiniRow(start, end)
}

internal fun timeLeft(positionMillis: Long, durationMillis: Long?): String? {
    val left = (durationMillis?.takeIf { it > 0 } ?: return null) - positionMillis
    val minutes = (left.coerceAtLeast(0) + 59_999) / 60_000
    return if (minutes >= 60) "${minutes / 60}h ${(minutes % 60).toString().padStart(2, '0')}m left" else "${minutes}m left"
}

internal fun miniLine(card: Card?, positionMillis: Long, durationMillis: Long?): String? =
    listOfNotNull(card?.identity?.episode?.caption() ?: card?.metadata?.year?.toString(), timeLeft(positionMillis, durationMillis))
        .joinToString(" · ").ifBlank { null }

internal fun miniChannelTitle(channel: LiveSurfChannel): String = "${channel.number} · ${channel.name}"

internal fun miniProgrammeLine(programs: List<LiveProgram>, nowMillis: Long): String? {
    val now = liveBannerNow(programs, nowMillis)
    val program = now.program ?: return null
    return "${program.title} · until ${liveTimeAt(now.endMillis, false)}"
}

private const val MiniCaptionMinimum = 12f
private const val CaptionShareOfHeight = 38f / 720f

internal fun CaptionLook.readableAt(height: Dp): CaptionLook {
    val drawn = height.value * CaptionShareOfHeight * scale
    return if (height.value <= 0 || drawn >= MiniCaptionMinimum) this else copy(scale = scale * MiniCaptionMinimum / drawn)
}

@Stable
internal class PlayerKeep {
    @Stable
    internal class Kept(stillWatching: StillWatching?) {
        val autoSkip = SegmentAutoSkip()
        val upNext = UpNext(stillWatching)
        var subtitle: Int? = null
    }

    private class Viewing {
        var playback: Any? = null
        var kept: Kept? = null
        var title: Any? = null
        var fill = mutableStateOf(false)
    }

    private var viewing = Viewing()

    fun end() { viewing = Viewing() }

    fun of(key: Any?, stillWatching: StillWatching?): Kept = with(viewing) {
        kept?.takeIf { playback == key } ?: Kept(stillWatching).also { playback = key; kept = it }
    }

    fun fillOf(key: Any?) = with(viewing) { if (title == key) fill else mutableStateOf(false).also { title = key; fill = it } }
}

internal val LocalPlayerKeep = compositionLocalOf<PlayerKeep?> { null }
