package org.viptv.app.features.live

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import org.jetbrains.compose.resources.stringResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.favourite_channel
import org.viptv.app.resources.remove_favourite_channel
import androidx.compose.ui.unit.dp
import org.viptv.app.format.formatTimeOfDay
import org.viptv.app.format.is24HourTime
import org.viptv.engine.wire.Card
import kotlin.math.ceil

data class LiveProgram(val id: String, val title: String, val start: Int, val end: Int,
    val description: String? = null, val artwork: String? = null, val flag: String? = null)
data class LiveChannel(val card: Card, val number: String? = null, val category: String? = null,
    val programs: List<LiveProgram> = emptyList(), val id: String = card.identity.id, val connectionId: String = card.provider_id, val groupId: String? = null, val favorite: Boolean = false,
    val emptySlot: Boolean = false, val displayName: String? = null,
    val sourceCount: Long? = null, val qualityLabel: String? = null, val health: String? = null, val epgSource: String? = null) {
    val name: String get() = liveChannelName(displayName, card.title)
    fun current(now: Int?) = now?.let { minute -> programs.firstOrNull { minute in it.start until it.end } }
    fun next(now: Int?) = now?.let { minute -> programs.firstOrNull { it.start > minute } }
}

internal fun LiveChannel.sourceCountLabel(): String? =
    sourceCount?.takeIf { it > 1L }?.let { "$it sources" }

internal fun LiveChannel.isOffline(): Boolean =
    health.equals("dead", ignoreCase = true)

internal fun LiveChannel.hasMetaBadges(): Boolean =
    !qualityLabel.isNullOrBlank() || sourceCountLabel() != null || isOffline()

data class LiveModeSummary(
    val mode: String? = null,
    val lineupLabel: String? = null,
    val hiddenGroupCount: Long = 0L,
) {
    val isLineup: Boolean get() = mode == "lineup"
    val isCombined: Boolean get() = mode == "combined"
    val subtitle: String?
        get() = when {
            isLineup -> lineupLabel ?: "Rebuilt lineup"
            isCombined -> "Combined sources"
            hiddenGroupCount > 0L -> if (hiddenGroupCount == 1L) "1 hidden category" else "$hiddenGroupCount hidden categories"
            else -> null
        }
}

internal fun liveLineupDisplayName(lineupId: String?, presets: List<org.viptv.app.connection.LiveLineupPreset> = emptyList()): String? {
    val id = lineupId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    presets.find { it.id == id }?.name?.let { return it }
    return when (id.lowercase()) {
        "us-combined", "us_combined" -> "US Combined"
        "uk-combined", "uk_combined" -> "UK Combined"
        "ca-telus", "ca_telus" -> "CA Telus"
        "es-movistar", "es_movistar" -> "ES Movistar+"
        "fr-canal", "fr_canal" -> "FR Canal+"
        "nl-kpn", "nl_kpn" -> "NL KPN"
        "au-foxtel", "au_foxtel" -> "AU Foxtel"
        "do-combined", "do_combined" -> "DO Combined"
        "pe-claro", "pe_claro" -> "PE Claro"
        else -> id.replace('-', ' ').replace('_', ' ').split(' ')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                if (part.length <= 2) part.uppercase()
                else part.replaceFirstChar { it.uppercaseChar() }
            }
    }
}

internal fun liveChannelName(displayName: String?, title: String): String = displayName?.takeIf { it.isNotBlank() } ?: title

internal fun org.viptv.engine.wire.LiveChannel.name(): String = liveChannelName(display_name, card.title)

internal fun LiveChannel.key(): String = card.provider_id + ":" + card.identity.id

private val liveMonogramSkip = setOf("uhd", "fhd", "hdr", "4k", "8k")

internal fun liveChannelMonogram(title: String): String? {
    val words = buildList {
        val word = StringBuilder()
        for (character in title.substringAfter('|', title)) {
            if (character.isLetterOrDigit()) word.append(character)
            else if (word.isNotEmpty()) { add(word.toString()); word.clear() }
        }
        if (word.isNotEmpty()) add(word.toString())
    }
    val chosen = words.filter { it.length > 2 && it.lowercase() !in liveMonogramSkip }.ifEmpty { words }
    return when {
        chosen.isEmpty() -> null
        chosen.size == 1 -> chosen.first().take(4).uppercase()
        else -> chosen.take(3).map { it.first().uppercaseChar() }.joinToString("")
    }
}

private val liveProgramPadding = 12.dp

private val liveProgramLabelWidth = 32.dp

internal fun liveGuideMinimumMinutes(minuteWidth: Dp, gap: Dp): Int =
    ceil((liveProgramPadding * 2 + liveProgramLabelWidth + gap) / minuteWidth).toInt().coerceAtLeast(1)

internal data class LiveGuideSlot(val program: LiveProgram, val begin: Int, val end: Int)

internal fun liveGuideSlots(programs: List<LiveProgram>, start: Int, span: Int, minimumMinutes: Int): List<LiveGuideSlot> {
    val slots = programs.mapNotNull { program ->
        val begin = maxOf(start, program.start)
        val end = minOf(start + span, program.end)
        if (end > begin) LiveGuideSlot(program, begin, end) else null
    }.sortedBy { it.begin }.toMutableList()
    while (true) {
        val index = slots.indexOfFirst { it.end - it.begin < minimumMinutes }
        if (index < 0) return slots
        val slot = slots[index]
        val previous = slots.getOrNull(index - 1)
        val next = slots.getOrNull(index + 1)
        when {
            previous != null && previous.end == slot.begin -> { slots[index - 1] = previous.copy(end = slot.end); slots.removeAt(index) }
            next != null && next.begin == slot.end -> { slots[index + 1] = next.copy(begin = slot.begin); slots.removeAt(index) }
            else -> slots.removeAt(index)
        }
    }
}

internal fun List<LiveGuideSlot>.initial(now: Int?): LiveGuideSlot? =
    find { now != null && now in it.program.start until it.program.end } ?: firstOrNull()

@androidx.compose.runtime.Composable
internal fun liveTime(minutes: Int, period: Boolean = false): String {
    LocalLiveClock.current?.let { return liveTimeAt(it.originMillis + minutes.toLong() * 60_000, period) }
    val dayMinute = (minutes % 1440 + 1440) % 1440
    return formatTimeOfDay(dayMinute / 60, dayMinute % 60, is24HourTime(), period)
}
internal fun liveProgress(program: LiveProgram?, now: Int?) =
    if (program != null && now != null && program.end > program.start) ((now - program.start).toFloat() / (program.end - program.start)).coerceIn(0f, 1f) else 0f

internal enum class LiveFraming { OnAir, Upcoming, Ended }

internal fun liveFraming(program: LiveProgram, now: Int?): LiveFraming = when {
    now == null || now in program.start until program.end -> LiveFraming.OnAir
    now < program.start -> LiveFraming.Upcoming
    else -> LiveFraming.Ended
}

internal fun liveLength(program: LiveProgram) = "${program.end - program.start} min"

@Composable
internal fun favouriteActionLabel(saved: Boolean): String =
    stringResource(if (saved) Res.string.remove_favourite_channel else Res.string.favourite_channel)

private fun liveRemaining(program: LiveProgram, now: Int) = "${(program.end - now).coerceAtLeast(0)} min left"

@androidx.compose.runtime.Composable
internal fun liveStatus(program: LiveProgram, now: Int?): String? = when (liveFraming(program, now)) {
    LiveFraming.OnAir -> now?.let { liveRemaining(program, it) }
    LiveFraming.Upcoming -> "Starts at ${liveTime(program.start)} · ${liveLength(program)}"
    LiveFraming.Ended -> "Ended"
}

@androidx.compose.runtime.Composable
internal fun liveRangeStatus(program: LiveProgram, now: Int?): String = when (liveFraming(program, now)) {
    LiveFraming.OnAir -> now?.let { " · ${liveRemaining(program, it)}" } ?: ""
    LiveFraming.Upcoming -> " · ${liveLength(program)}"
    LiveFraming.Ended -> " · Ended"
}
