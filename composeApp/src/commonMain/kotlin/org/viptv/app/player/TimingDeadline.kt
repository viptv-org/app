package org.viptv.app.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal fun PlaybackInput.monitorTimingRequests(scope: CoroutineScope) {
    scope.launch {
        offsets.audioRequests.collectLatest { request ->
            delay(1_500)
            offsets.audioRefused(request)
        }
    }
    scope.launch {
        subtitleSync.requests.collectLatest { request ->
            delay(1_500)
            subtitleSync.refused(request)
        }
    }
}
