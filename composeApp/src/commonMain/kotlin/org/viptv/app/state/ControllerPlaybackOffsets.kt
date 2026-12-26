package org.viptv.app.state

import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTimingRelease
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal fun ApplicationController.rememberPlaybackOffsets(input: PlaybackInput, profile: String, card: Card) {
    input.subtitleSync.setPreference(sourceMemory.automaticSubtitleTiming(profile))
    val identity = input.timingRelease?.stableIdentity ?: return
    val release = exactTimingReleaseKey(profile, card, identity) ?: return
    fun active() = mutable.value.playback === input && mutable.value.selectedProfile == profile
    input.offsets.readAudio = { audio -> sourceMemory.timingOffset(release, audio, null).takeIf { active() } }
    input.offsets.writeAudio = { audio, offset -> if (active()) sourceMemory.rememberTimingOffset(release, audio, null, offset) }
    input.subtitleSync.readManual = { identity -> sourceMemory.timingOffset(release, identity.audio, identity.subtitle).takeIf { active() } }
    input.subtitleSync.writeManual = { identity, offset -> if (active()) sourceMemory.rememberTimingOffset(release, identity.audio, identity.subtitle, offset) }
}

internal fun ApplicationController.setAutomaticSubtitleTiming(enabled: Boolean) {
    val state = mutable.value
    val profile = state.selectedProfile ?: return
    val input = state.playback ?: return
    if (input.subtitleSync.ui.value.qualified) {
        sourceMemory.setAutomaticSubtitleTiming(profile, enabled)
        input.subtitleSync.setPreference(enabled)
    } else if (!enabled) input.subtitleSync.setPreference(false)
}


internal fun playbackTimingRelease(profile: String, card: Card, source: SourceCandidate,
    authorizedRelease: String? = null, allowProviderFingerprint: Boolean = true): PlaybackTimingRelease {
    val stableIdentity = source.stableTimingSource(authorizedRelease, allowProviderFingerprint)
    return PlaybackTimingRelease(profile, card.timingMediaIdentity(), card.provider_id, source.provider_id,
        source.id.takeUnless { stableIdentity != null }, stableIdentity)
}
