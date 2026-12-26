package org.viptv.app.features.player

import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.languageCode
import org.viptv.app.player.languageName

internal data class SubtitleRelease(val track: PlaybackTrack, val title: String, val detail: String)

internal data class ProviderSubtitleGroup(val language: String, val releases: List<SubtitleRelease>) {
    val selected: Boolean get() = releases.any { it.track.selected }
}

internal fun providerSubtitleGroups(tracks: List<PlaybackTrack>): List<ProviderSubtitleGroup> =
    tracks.filter { it.fromProvider }.groupBy { languageCode(it.language) ?: it.language }.values.map { entries ->
        val language = languageName(entries.first().language)?.takeIf { it.length > 3 } ?: "Unknown language"
        ProviderSubtitleGroup(language, entries.mapIndexed { index, track ->
            val label = track.label.substringBefore(" · ").trim()
            val title = track.name ?: label.takeUnless { languageCode(it) == languageCode(track.language) }
                ?.takeIf { it.isNotEmpty() } ?: if (entries.size == 1) language else "Release ${index + 1}"
            val source = track.detail ?: track.label.substringAfter(" · ", "").trim().ifEmpty { null }
            val facts = listOfNotNull(language.takeUnless { it == title }, source,
                "SDH".takeIf { track.hearingImpaired }, "Forced".takeIf { track.forced })
            SubtitleRelease(track, title, facts.distinct().joinToString(" · "))
        })
    }

internal fun providerSubtitleSource(label: String?): String = label.orEmpty().substringAfter(" · ").trim()

internal fun providerSubtitleName(language: String?, label: String?): String =
    languageName(language) ?: languageCode(language) ?: label.orEmpty().substringBefore(" · ").trim()

internal fun providerSubtitleLine(language: String?, label: String?): String =
    listOf(providerSubtitleName(language, label), providerSubtitleSource(label)).filter(String::isNotEmpty).distinct().joinToString(" · ")

internal fun PlaybackTrack.embeddedSubtitleTitle(): String = name ?: label
internal fun PlaybackTrack.embeddedSubtitleDetail(): String? = name?.let { languageName(language) }?.takeIf { it != name }
