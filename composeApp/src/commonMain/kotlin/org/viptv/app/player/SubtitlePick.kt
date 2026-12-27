package org.viptv.app.player

import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.connection.subtitleMode
import org.viptv.engine.wire.SubtitleCandidate

internal sealed interface SubtitlePick {
    data object Off : SubtitlePick
    data class Track(val language: String?, val signsOnly: Boolean, val provider: String?, val title: String) : SubtitlePick
}

internal data class SubtitleRule(val mode: String, val language: String?)

internal val ProfilePreferences.subtitleRule: SubtitleRule get() = SubtitleRule(subtitleMode, languageTag(preferred_subtitle_language))

internal fun PlaybackTrack.asSubtitlePick(candidate: SubtitleCandidate?) = SubtitlePick.Track(languageTag(language),
    signsOnlySubtitle(if (candidate == null) name else candidate.label, forced), candidate?.provider_id, candidate?.label ?: label)

internal fun SubtitlePick.Track.bestOf(tracks: List<PlaybackTrack>, candidate: (PlaybackTrack) -> SubtitleCandidate?): PlaybackTrack? =
    tracks.map { it to it.asSubtitlePick(candidate(it)) }
        .filter { (_, offer) -> offer.signsOnly == signsOnly &&
            if (language == null) offer.language == null && offer.title == title else sameLanguage(offer.language, language) }
        .maxWithOrNull(compareBy({ (_, offer) -> sameRegion(offer.language, language) }, { (_, offer) -> offer.provider == provider },
            { (_, offer) -> offer.title == title }, { (track, _) -> track.default }))?.first

internal class SubtitlePicks(private val rule: () -> SubtitleRule?) {
    private class Choice(val pick: SubtitlePick?, val rule: SubtitleRule?)

    private var title: String? = null
    private var choice: Choice? = null

    val current: SubtitlePick? get() {
        val made = choice ?: return null
        val now = rule()
        return made.pick.takeIf { made.rule == null || now == null || made.rule == now }
    }

    fun play(title: String) {
        if (title == this.title) return
        this.title = title
        choice = null
    }

    fun choose(pick: SubtitlePick?): () -> Unit {
        val before = choice
        val made = Choice(pick, rule())
        choice = made
        return { if (choice === made) choice = before }
    }

    fun ruleSaved() {
        if (current == null) choice = null
    }

    fun end() {
        title = null
        choice = null
    }
}
