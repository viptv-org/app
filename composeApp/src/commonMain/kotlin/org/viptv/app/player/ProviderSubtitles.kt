package org.viptv.app.player

// UI track IDs are session-local; provider URLs stay behind the content loader.
internal fun PlaybackInput.providerSubtitle(id: Int?) = id?.let { track ->
    providerSubtitleId(track)?.let { selected -> providerSubtitles.value.find { it.id == selected } }
}

internal fun PlaybackInput.providerTracks(selected: String?) = providerSubtitles.value.map { candidate ->
    PlaybackTrack(providerTrackId(candidate.id), candidate.label, candidate.id == selected, candidate.language)
}

// A new lease can issue new opaque caption IDs: never guess among duplicate labels.
internal fun matchingProviderSubtitle(previous: org.viptv.engine.wire.SubtitleCandidate,
    candidates: List<org.viptv.engine.wire.SubtitleCandidate>): org.viptv.engine.wire.SubtitleCandidate? {
    val sameChoice = providerReleaseCandidates(previous, candidates)
    return sameChoice.singleOrNull { it.id == previous.id } ?: sameChoice.singleOrNull()
}

internal fun providerReleaseCandidates(previous: org.viptv.engine.wire.SubtitleCandidate,
    candidates: List<org.viptv.engine.wire.SubtitleCandidate>): List<org.viptv.engine.wire.SubtitleCandidate> =
    candidates.filter { it.provider_id == previous.provider_id && it.language == previous.language && it.label == previous.label }


internal data class PlaybackTimingRelease(
    val profile: String,
    val title: org.viptv.engine.wire.MediaIdentity,
    val titleProvider: String,
    val sourceProvider: String,
    val sourceId: String?,
    val stableIdentity: String?,
)

internal fun String?.timingReleaseToken(): String? =
    this?.takeIf { it.length == 64 && it.all { char -> char in '0'..'9' || char in 'a'..'f' } }

internal data class GatewayAudioIdentity(val inputIndex: Int, val language: String?, val muxed: Boolean = true) {
    fun timingKey(tracks: List<PlaybackTrack>, exactRelease: Boolean): String? {
        val track = tracks.singleOrNull()?.takeIf { it.selected }
        if (track == null && !(tracks.isEmpty() && muxed)) return null
        val actual = languageCode(track?.language)
        if (language != null && actual != null && actual != language) return null
        val authority = if (exactRelease) "exact" else "session"
        return "$authority:gateway-audio:$inputIndex:${(language ?: actual).orEmpty()}"
    }
}

internal class ProviderReopenIntent(
    val release: PlaybackTimingRelease,
    val candidate: org.viptv.engine.wire.SubtitleCandidate,
    val bytes: ByteArray,
    val audio: String,
    val manual: ConfirmedSubtitleDelay?,
)

internal data class PlaybackTrackRestore(
    val audio: PlaybackTrack?,
    val subtitle: PlaybackTrack?,
    val provider: ProviderReopenIntent?,
)
