package org.viptv.app.downloads

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.app.player.languageCode
import org.viptv.app.player.signsOnlySubtitle
import org.viptv.engine.wire.SourceCandidate

internal const val MAX_REPLACEMENTS = 2
internal const val MAX_REPLACEMENT_BYTES = 5L shl 30

internal class DownloadLanguages(preferences: ProfilePreferences?) {
    val wanted: String = languageCode(preferences?.preferred_subtitle_language) ?: languageCode(preferences?.preferred_audio_language) ?: "en"
    private val subtitles = preferences != null && preferences.subtitleMode != "never"
    private val understood = setOfNotNull(wanted,
        languageCode(preferences?.preferred_audio_language)?.takeIf { preferences?.subtitleMode != "always" })

    fun missing(tracks: List<DownloadTrack>, subtitlesListed: Boolean, named: List<String>): String? {
        if (!subtitles) return null
        val audio = tracks.filter { it.kind == "audio" }.map { languageCode(it.language) }
        val dialogue = tracks.filter { it.kind == "subtitle" && !signsOnlySubtitle(it.label, it.forced) }
        return when {
            audio.isEmpty() || audio.any { it == null || it in understood } -> null
            dialogue.any { track -> languageCode(track.language).let { it == null || it in understood } } -> null
            dialogue.none { it.embedded } && (!subtitlesListed || named.any { languageCode(it) in understood }) -> null
            else -> wanted
        }
    }

    fun names(source: SourceCandidate): Boolean {
        val spoken = source.audio_languages.mapNotNull(::languageCode)
        val unnamedDub = source.audio_flags.any { it == "dual" || it == "multi" } || spoken.isEmpty() && "dubbed" in source.audio_flags
        return !subtitles || source.subtitle_languages.isEmpty() || unnamedDub ||
            source.subtitle_languages.any { languageCode(it) in understood } || spoken.any { it in understood }
    }
}

internal fun missingSubtitles(item: DownloadItem, preferences: ProfilePreferences): String? =
    if (item.state != DownloadState.Completed || !item.tracksKnown) null
    else DownloadLanguages(preferences).missing(item.tracks, item.subtitlesListed, item.namedSubtitles)

internal fun DownloadRecord.unfit(source: SourceCandidate): Boolean = unfit.any { sameRelease(it, listOf(source)) != null }

internal fun DownloadRecord.picked(): Boolean =
    pinned || release?.binge_group != null && release.binge_group == source?.binge_group && release.provider_id == source.provider_id

internal fun unfitInSeries(records: List<DownloadRecord>, record: DownloadRecord): List<SourceCandidate> {
    val series = record.card.parent_identity ?: return emptyList()
    return records.filter { it.id != record.id && it.profileId == record.profileId && it.card.parent_identity == series }.flatMap { it.unfit }
}
