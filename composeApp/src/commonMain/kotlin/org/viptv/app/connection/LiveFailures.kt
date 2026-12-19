package org.viptv.app.connection

import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

internal const val LiveChannelsWarmingCode = "live_channels_warming"
internal const val ChannelNotFoundCode = "channel_not_found"

internal val LiveWarmingDelays = listOf(2.seconds, 4.seconds, 8.seconds)

internal val RemoteFailure.liveChannelsWarming: Boolean get() = status == 503 && code == LiveChannelsWarmingCode
internal val RemoteFailure.channelNotFound: Boolean get() = status == 404 && code == ChannelNotFoundCode

internal suspend fun <T> retryLiveWarming(block: suspend () -> T): T {
    var attempt = 0
    while (true) {
        try { return block() }
        catch (error: RemoteFailure) {
            if (!error.liveChannelsWarming) throw error
            val wait = LiveWarmingDelays.getOrNull(attempt++) ?: throw error
            delay(wait)
        }
    }
}
