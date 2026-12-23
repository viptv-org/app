package org.viptv.app.features.player

import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.languageName
import org.viptv.app.player.languageCode

internal data class SubtitleGroup(val primary: String, val source: String?, val selected: Boolean, val ids: List<Int>) {
    val fromProvider: Boolean get() = ids.first() < 0
}

// Provider captions arrive as one track per source ("eng · OpenSubtitles v3") with a negative id;
// embedded captions keep their own row. Several sources of one language become one entry.
internal fun groupSubtitleTracks(tracks: List<PlaybackTrack>): List<SubtitleGroup> = buildList {
    val provider = linkedMapOf<String, MutableList<PlaybackTrack>>()
    val plain = mutableListOf<PlaybackTrack>()
    for (track in tracks) {
        if (track.fromProvider) provider.getOrPut(providerKey(track)) { mutableListOf() } += track else plain += track
    }
    for ((key, entries) in provider) {
        val sources = entries.map { providerSubtitleSource(it.label) }.filter(String::isNotEmpty).distinct()
        add(SubtitleGroup(providerSubtitleName(entries.first().language, entries.first().label),
            sources.joinToString(" · "), entries.any { it.selected }, entries.map { it.id }))
    }
    for (track in plain) add(SubtitleGroup(track.name ?: track.label, track.name?.let { languageName(track.language) },
        track.selected, listOf(track.id)))
}

internal fun providerSubtitleSource(label: String?): String = label.orEmpty().substringAfter(" · ").trim()

internal fun providerSubtitleName(language: String?, label: String?): String =
    languageName(language) ?: languageCode(language) ?: label.orEmpty().substringBefore(" · ").trim()

internal fun providerSubtitleLine(language: String?, label: String?): String =
    listOf(providerSubtitleName(language, label), providerSubtitleSource(label)).filter(String::isNotEmpty).distinct().joinToString(" · ")

private fun providerKey(track: PlaybackTrack): String =
    languageCode(track.language) ?: providerSubtitleName(track.language, track.label)