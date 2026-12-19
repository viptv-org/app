package org.viptv.app.state

import org.viptv.app.connection.*
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.SourceCandidate

internal fun ApplicationController.dropLiveChannel(channel: String) {
    mutable.value.selectedProfile?.let { sourceMemory.forgetChannel(it, channel) }
    updateState { next ->
        next.copy(
            livePage = next.livePage?.let { page -> page.copy(channels = page.channels.filterNot { it.id == channel }) },
            liveRecent = next.liveRecent.filterNot { it.id == channel },
            liveGuides = next.liveGuides - channel,
            liveFavorites = next.liveFavorites - channel,
            liveGuideChannel = next.liveGuideChannel?.takeIf { it != channel },
        )
    }
}

internal suspend fun ApplicationController.liveSourcesOf(remote: RemoteConnection?, device: LocalConnection?, profile: String, channel: String): List<SourceCandidate> =
    try {
        retryLiveWarming { device?.liveSources(profile, channel) ?: requireNotNull(remote).liveSources(profile, channel) }
    } catch (error: RemoteFailure) {
        if (error.channelNotFound) dropLiveChannel(channel)
        throw error
    }

internal suspend fun ApplicationController.liveGuideOf(remote: RemoteConnection?, device: LocalConnection?, profile: String, channel: String): LiveGuide =
    try {
        retryLiveWarming { device?.liveGuide(profile, channel) ?: requireNotNull(remote).liveGuide(profile, channel) }
    } catch (error: RemoteFailure) {
        if (error.channelNotFound) dropLiveChannel(channel)
        throw error
    }
