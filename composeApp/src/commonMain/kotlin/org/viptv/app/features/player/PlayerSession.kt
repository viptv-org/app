package org.viptv.app.features.player

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.viptv.app.connection.skipCredits
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.liveClock
import org.viptv.app.features.settings.DevicePlaybackPreferences
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.Card

internal interface SessionPlayer : OwnedPlayer {
    fun start()
    fun close()
}

internal interface PlayerSessionHost {
    val owner: PlaybackOwner
    val externalScreen: ExternalScreen?
    val screenPicker: ExternalScreenPicker? get() = null
    val picture: PlayerPicture? get() = null
    fun settings(): DevicePlaybackPreferences
    fun player(input: PlaybackInput, scope: CoroutineScope, observe: (PlayerFact) -> Unit): SessionPlayer
    fun engage(command: (MediaRemoteCommand, Long?, MediaSeekPhase?) -> Boolean)
    fun disengage()
    fun keepRunning(busy: Boolean)
    suspend fun showArtwork(artwork: MediaSessionArtwork?)
}

internal val LocalPlayerSessions = staticCompositionLocalOf<((ApplicationController, CoroutineScope) -> PlayerSession)?> { null }
internal val LocalPlayerSession = staticCompositionLocalOf<PlayerSession?> { null }

@Stable
internal class SessionPlayback(val input: PlaybackInput, private val owner: PlaybackOwner, scope: CoroutineScope,
    host: PlayerSessionHost, report: (SessionPlayback, PlayerFact) -> Unit) {
    val player: SessionPlayer = host.player(input, scope, ::observe)
    val owned = OwnedPlayback(player, input.live, reopensToSeek = input.remoteSeek != null, speed = input.chosenSpeed) { report(this, it) }
    var paused: Boolean? = null
    private var tracks: PlayerFact? = null
    private var progress: PlayerFact? = null
    private var status: PlayerFact? = null
    private var screen: ((PlayerFact) -> Unit)? = null
    val attached: Boolean get() = screen != null

    fun observe(fact: PlayerFact) = owner.observe(owned, fact)

    fun show(fact: PlayerFact) {
        when (fact) {
            is PlayerFact.Tracks -> tracks = fact
            is PlayerFact.Progress -> progress = fact
            is PlayerFact.Status -> status = fact
            else -> Unit
        }
        screen?.invoke(fact)
    }

    fun attach(screen: (PlayerFact) -> Unit) {
        this.screen = screen
        listOfNotNull(tracks, progress, status).forEach(screen)
    }

    fun detach(screen: (PlayerFact) -> Unit) { if (this.screen === screen) this.screen = null }
}

// Compose draws no frames in the background, so nothing here may wait for a recomposition.
@Stable
internal class PlayerSession(private val controller: ApplicationController, private val host: PlayerSessionHost, parent: CoroutineScope,
    private val clock: suspend () -> Long = ::countdownTick, private val nowMillis: () -> Long = { liveClock().nowMillis }) {
    private class Rule(val key: Any, val upNext: UpNext)

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val owner = host.owner
    private var rule by mutableStateOf<Rule?>(null)
    var playback by mutableStateOf<SessionPlayback?>(null)
        private set
    val externalScreen: ExternalScreen? get() = host.externalScreen
    val screenPicker: ExternalScreenPicker? get() = host.screenPicker
    val picture: PlayerPicture? get() = host.picture
    val speed: Double get() = owner.speed
    var sought: ((Long) -> Unit)? = null
    private var engaged = false
    private var failed: PlaybackInput? = null
    private var position: Long? = null
    private var duration: Long? = null
    private var terms: () -> UpNextTerms = { UpNextTerms() }
    private var entry: () -> MediaSessionState? = { null }
    private var next: (() -> Unit)? = null
    private var previous: (() -> Unit)? = null
    private var loaded: List<Any?>? = null
    private var guided: String? = null
    private var counted: NextEpisodeCountdown? = null
    private var counting: Job? = null
    private var programmes: Job? = null
    private var artwork: MediaSessionArtwork? = null
    private var artworkJob: Job? = null
    private var saving: Job? = null
    private var refreshing = false
    private var stale = false

    init {
        scope.launch { controller.state.collect { refresh() } }
    }

    fun upNext(key: Any?): UpNext? = rule?.takeIf { it.key == key }?.upNext

    fun hold(upNext: UpNext, held: Boolean) {
        upNext.held = held
        if (rule?.upNext === upNext) offer()
    }

    fun seekTo(playback: SessionPlayback, positionMillis: Long) {
        if (this.playback !== playback) return
        position = positionMillis
        owner.seekTo(positionMillis)
        offer()
    }

    fun command(command: MediaRemoteCommand, positionMillis: Long? = null, phase: MediaSeekPhase? = null): Boolean {
        val countdown = rule?.upNext?.countdown
        if (!owner.command(command, positionMillis, phase)) return false
        host.picture?.resume()
        controller.viewerInput()
        countdown?.cancel()
        refresh()
        return true
    }

    fun close() {
        scope.cancel()
        closePlayback()
        disengage()
        rule = null
    }

    private fun refresh() {
        stale = true
        if (refreshing) return
        refreshing = true
        try { while (stale) { stale = false; follow(controller.state.value) } } finally { refreshing = false }
    }

    private fun follow(state: ApplicationState) {
        if (state.screen != Screen.Player) {
            closePlayback()
            endRule()
            if (engaged && state.opensPlayback()) host.keepRunning(true) else disengage()
            return
        }
        if (!engaged) engage()
        val current = state.currentPlayback()
        val input = current.input
        val key = playerScreenKey(current.key, state.playbackFailure)
        if (rule?.key != key) {
            closePlayback()
            endRule()
            position = null
            duration = input?.believedMillis
            rule = Rule(key, UpNext(controller.stillWatching))
        }
        val stopped = state.playbackFailure != null || failed != null && failed === input
        val wanted = if (stopped) null else input ?: playback?.input
        val opens = wanted != null && playback?.input !== wanted
        if (playback?.input !== wanted) {
            closePlayback()
            wanted?.let(::open)
        }
        val dismissed = opens && host.picture?.dismissed == true
        if (dismissed) controller.setPlaybackPaused(true)
        val paused = dismissed || state.paused || input == null
        playback?.takeIf { it.paused != paused }?.let { it.paused = paused; owner.compose(it.owned, paused) }
        load(state)
        describe(state, current, stopped)
        rule?.upNext?.paused(state.paused)
        offer()
        if (state.playbackFailure != null && !state.opensPlayback()) host.picture?.endWindow()
    }

    private fun open(input: PlaybackInput) {
        input.initialVolume = host.settings().volume
        val opened = SessionPlayback(input, owner, scope, host, ::observe)
        playback = opened
        owner.open(opened.owned)
        opened.player.start()
    }

    private fun closePlayback() {
        val closed = playback ?: return
        playback = null
        owner.close(closed.owned)
        closed.player.close()
    }

    private fun endRule() {
        counting?.cancel(); counting = null
        rule?.upNext?.countdown?.cancel()
        rule = null
    }

    private fun engage() {
        engaged = true
        host.engage(::command)
        owner.attach(PlaybackControls(setPaused = { paused -> saved { controller.setPlaybackPaused(paused) } }, sought = ::seekedOutside,
            next = { next?.invoke() }, previous = { previous?.invoke() },
            savePosition = { saved(controller::savePosition); offer() }, touched = { host.picture?.resume(); controller.viewerInput() }))
    }

    private fun disengage() {
        if (!engaged) return
        engaged = false
        loaded = null; guided = null; artwork = null; next = null; previous = null; entry = { null }
        programmes?.cancel(); programmes = null
        artworkJob?.cancel(); artworkJob = null
        saving = null
        host.keepRunning(false)
        owner.release()
        host.disengage()
    }

    private fun observe(from: SessionPlayback, reported: PlayerFact) {
        if (playback !== from || controller.state.value.currentPlayback().input !== from.input) return
        val fact = from.input.observed(reported)
        when (fact) {
            is PlayerFact.Status -> rule?.upNext?.status(fact.endsTitle(from.input))
            is PlayerFact.Progress -> { duration = fact.durationOr(duration, from.input); position = owner.seekTarget ?: fact.positionMillis }
            else -> if (fact.stopsRenderer(from.input)) failed = from.input
        }
        from.show(fact)
        controller.observePlaybackFor(from.input, fact)
        when (fact) {
            is PlayerFact.Progress -> offer()
            is PlayerFact.Status, PlayerFact.Failed, PlayerFact.Stuck, PlayerFact.Undecodable, is PlayerFact.CutShort -> refresh()
            else -> Unit
        }
    }

    private fun load(state: ApplicationState) {
        val card = state.sourceTitle
        val wanted = listOf(state.playback, state.selectedProfile, card?.identity, card?.provider_id, card?.parent_identity)
        controller.stillWatching.playing(card)
        if (wanted == loaded) return
        loaded = wanted
        controller.loadNextEpisode()
        controller.loadPlaybackSeason()
    }

    private fun describe(state: ApplicationState, current: CurrentPlayback, stopped: Boolean) {
        val upNext = rule?.upNext ?: return
        val title = state.playingTitle()
        val surf = controller.playingSurf(state)
        val channel = controller.playingChannel(state, current.input)
        val chrome = playerChromePolicy(current.input, title.card, duration, renderingLive = playback?.input?.live == true,
            liveReconnecting = state.liveReconnecting, liveChannel = channel != null, liveSurfPlaying = surf?.playing != null)
        val preferences = current.input?.preferences ?: state.preferences?.preferences
        val steps = episodeSteps(title.card, title.episodes, title.next.takeIf { preferences?.next_episode_button != false }, chrome)
        next = if (chrome.live) surf?.let { { step(it, 1) } } else steps.next?.let { { play(it) } }
        previous = if (chrome.live) surf?.let { { step(it, -1) } } else steps.previous?.let { { play(it) } }
        terms = {
            val settings = host.settings()
            upNextTerms(steps.next, current.segments, preferences?.skipCredits != false, position, duration, stopped,
                nextEpisodeAutoplays(settings.autoplayNext, title.card, chrome.live) && controller.nextEpisodePlayable(steps.next), settings.stillWatchingEpisodes)
        }
        entry = {
            mediaSessionState(MediaSessionSnapshot(
                metadata = playbackSessionMetadata(current.input, title.card, state.sourceTitle, title.show, chrome.live, channel,
                    channel?.let { state.liveGuides[it.id]?.programs }.orEmpty(), nowMillis()),
                live = chrome.live, ended = upNext.ended && upNext.episode == null, stopped = stopped, paused = state.paused,
                positionMillis = position ?: 0L, durationMillis = duration, playbackRate = owner.speed, seekable = chrome.showsSeek,
                next = next != null, previous = previous != null))
        }
        followChannel(surf, channel?.id, chrome.live)
    }

    private fun followChannel(surf: LiveSurf?, channel: String?, live: Boolean) {
        if (channel != guided) { guided = channel; channel?.let { controller.loadPlayingGuides(surf, it) } }
        if (!live) { programmes?.cancel(); programmes = null }
        else if (programmes == null) programmes = scope.launch { while (true) { delay(LiveProgrammeRefreshMillis); publish() } }
    }

    private fun offer() {
        val upNext = rule?.upNext ?: return
        upNext.terms = terms()
        upNext.offer()
        if (host.picture?.dismissed == true) upNext.countdown.cancel()
        if (upNext.episode != null && upNext.countdown !== counted) {
            counted = upNext.countdown
            counting = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                upNext.count(clock) { controller.playEpisode(it) }
                keepRunning()
            }
        }
        publish()
        keepRunning()
    }

    private fun publish() {
        val state = entry()
        owner.describe(state, upNext = rule?.upNext?.episode != null)
        val picture = state?.metadata?.preferredArtwork()
        if (state == null || picture == artwork) return
        artwork = picture
        artworkJob?.cancel()
        artworkJob = scope.launch { host.showArtwork(picture) }
    }

    private fun saved(change: () -> Unit) {
        change()
        val write = controller.progressJob?.takeIf { it.isActive } ?: return
        saving = write
        keepRunning()
        scope.launch {
            write.join()
            if (saving === write) { saving = null; keepRunning() }
        }
    }

    private fun keepRunning() {
        val state = controller.state.value
        val upNext = rule?.upNext
        host.keepRunning(engaged && (saving != null || state.opensPlayback() || upNext?.countdown?.running == true || upNext?.ended == true && state.nextEpisodeLoading))
    }

    private fun play(card: Card) {
        if (controller.nextEpisodePlayable(card)) rule?.upNext?.close()
        controller.playEpisode(card)
    }

    private fun step(surf: LiveSurf, by: Int) {
        surf.step(by)
        refresh()
    }

    private fun seekedOutside(positionMillis: Long) {
        position = positionMillis
        playback?.input?.place?.sought(positionMillis, chosen = true)
        rule?.upNext?.seeked(positionMillis)
        if (playback?.attached == true) sought?.invoke(positionMillis)
        offer()
    }
}

private fun ApplicationState.opensPlayback(): Boolean = fallbackNotice != null || liveReconnecting || playbackFailure == null &&
    (startup != null || openingSource != null || playback != null && presentation == null && !paused)

private val countdownOrigin = TimeSource.Monotonic.markNow()

private suspend fun countdownTick(): Long {
    if (currentCoroutineContext()[MonotonicFrameClock] == null) delay(FramelessTickMillis)
    else withTimeoutOrNull(FramelessTickMillis) { withFrameMillis { } }
    return countdownOrigin.elapsedNow().inWholeMilliseconds
}

private const val FramelessTickMillis = 100L
