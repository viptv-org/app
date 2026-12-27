package org.viptv.app.features.player

import androidx.compose.runtime.*
import org.viptv.app.connection.cardLookupKey
import org.viptv.engine.wire.Card

internal data class UpNextTerms(
    val next: Card? = null,
    val creditsStart: Long? = null,
    val creditsReached: Boolean = false,
    val stopped: Boolean = false,
    val autoplays: Boolean = false,
    val stillWatchingEpisodes: Int = 0,
)

internal fun upNextTerms(next: Card?, skips: List<TvSkipRange>, skipCredits: Boolean, positionMillis: Long?, durationMillis: Long?,
    stopped: Boolean, autoplays: Boolean, stillWatchingEpisodes: Int): UpNextTerms {
    val creditsStart = skips.endCreditsStart(skipCredits, durationMillis)
    return UpNextTerms(next, creditsStart, creditsStart != null && positionMillis != null && positionMillis >= creditsStart,
        stopped, autoplays, stillWatchingEpisodes)
}

@Stable
internal class UpNext(private val stillWatching: StillWatching? = null) {
    var terms = UpNextTerms()
    var held = false
    var opened: () -> Unit = {}
    var withdrawn: () -> Unit = {}
    var ended by mutableStateOf(false)
        private set
    var episode by mutableStateOf<Card?>(null)
        private set
    var asking by mutableStateOf(false)
        private set
    var countdown by mutableStateOf(NextEpisodeCountdown().apply { cancel() })
        private set
    private var endDismissed by mutableStateOf(false)
    private var creditsDismissed by mutableStateOf(false)
    private var autoplays = false
    private var paused: Boolean? = null

    fun due(terms: UpNextTerms): Boolean = ended && !endDismissed || terms.creditsReached && !creditsDismissed

    fun status(ended: Boolean) {
        if (this.ended && !ended) countdown.cancel()
        if (!ended) endDismissed = false
        this.ended = ended
    }

    fun seeked(target: Long) { if (terms.creditsStart?.let { target < it } == true) creditsDismissed = false }

    fun paused(value: Boolean) {
        if (value && paused == false && !ended) countdown.cancel()
        paused = value
    }

    fun offer() {
        val next = terms.next
        val shown = episode
        if (shown != null && next?.let(::cardLookupKey) != cardLookupKey(shown)) hide()
        if (episode == null && next != null && !held && !terms.stopped && due(terms)) {
            countdown = NextEpisodeCountdown()
            decideAutoplay()
            episode = next
            opened()
        } else if (episode != null && autoplays != terms.autoplays) decideAutoplay()
        if (shown != null && episode == null) withdrawn()
    }

    fun dismiss() { endDismissed = ended; creditsDismissed = true; hide() }

    fun stop() { if (episode != null) dismiss() }

    fun close() { endDismissed = true; creditsDismissed = true; hide() }

    fun take(): Card? {
        val next = terms.next?.takeIf { next -> episode?.let(::cardLookupKey) == cardLookupKey(next) } ?: return null
        close()
        return next
    }

    suspend fun count(clock: suspend () -> Long, play: (Card) -> Unit) =
        countdown.run(clock) { take()?.let { stillWatching?.autoAdvanced(it); play(it) } }

    private fun hide() { episode = null; asking = false; countdown.cancel() }

    private fun decideAutoplay() {
        autoplays = terms.autoplays
        asking = autoplays && stillWatching?.asks(terms.stillWatchingEpisodes) == true
        if (!autoplays || asking) countdown.cancel()
    }
}

@Composable
internal fun UpNextEffects(upNext: UpNext, terms: UpNextTerms, paused: Boolean, held: Boolean = false, shown: Boolean = true, play: (Card) -> Unit) {
    val latestPlay by rememberUpdatedState(play)
    LaunchedEffect(upNext, terms, upNext.due(terms), held, upNext.episode) { upNext.terms = terms; upNext.held = held; upNext.offer() }
    LaunchedEffect(upNext, paused) { upNext.paused(paused) }
    LaunchedEffect(upNext.countdown, shown) { if (shown) upNext.count({ withFrameMillis { it } }) { latestPlay(it) } }
}
