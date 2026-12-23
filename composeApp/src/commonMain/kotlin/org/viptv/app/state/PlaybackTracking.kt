package org.viptv.app.state

import kotlinx.coroutines.*
import org.viptv.app.connection.PlaybackEvent
import org.viptv.app.connection.TrackingReceipt
import org.viptv.app.player.PlayerFact
import kotlin.concurrent.Volatile

internal class PlaybackTracking(
    private val scope: CoroutineScope,
    private val emit: suspend (PlaybackEvent, Long, Long?, Boolean) -> TrackingReceipt?,
) {
    private var previous: Job? = null
    private var last: PlaybackEvent? = null
    private var retired = false
    @Volatile private var sent = 0
    @Volatile private var ignoredStart = 0

    fun transition(event: PlaybackEvent, progress: PlayerFact.Progress?, ended: Boolean = false): Job? =
        if (retired || last == event) previous else send(event, progress, ended)

    fun progressed(progress: PlayerFact.Progress) {
        if (!retired && last == PlaybackEvent.Start && ignoredStart == sent && progress.rewatches()) send(PlaybackEvent.Start, progress)
    }

    private fun PlayerFact.Progress.rewatches() = reachedRewatchThreshold(positionMillis, durationMillis)

    private fun send(event: PlaybackEvent, progress: PlayerFact.Progress?, ended: Boolean = false): Job {
        if (event == PlaybackEvent.Stop) retired = true
        last = event
        val number = ++sent
        val prior = previous
        return scope.launch(start = if (event == PlaybackEvent.Stop) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) {
            withContext(if (event == PlaybackEvent.Stop) NonCancellable else currentCoroutineContext()) {
            prior?.join()
            try {
                val receipt = withTimeout(5_000) { emit(event, progress?.positionMillis ?: 0, progress?.durationMillis, ended) }
                if (event == PlaybackEvent.Start && receipt?.finishedTitle == true && progress?.rewatches() != true) ignoredStart = number
            } catch (error: CancellationException) {
                if (error !is TimeoutCancellationException) throw error
            } catch (_: Exception) { }
            }
        }.also { previous = it }
    }
}
