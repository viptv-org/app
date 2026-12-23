package org.viptv.app.player

// Positions are on the title clock.
internal interface OwnedPlayer {
    val rate: Double
    val advancing: Boolean
    val positionMillis: Long
    val durationMillis: Long?
    fun play(speed: Double)
    fun pause()
    fun seekTo(positionMillis: Long, settled: () -> Unit)
    fun showVideo(visible: Boolean)
}

internal class OwnedPlayback(
    val player: OwnedPlayer,
    val live: Boolean = false,
    val reopensToSeek: Boolean = false,
    val report: (PlayerFact) -> Unit,
)

internal class PlaybackControls(
    val setPaused: (Boolean) -> Unit,
    val sought: (Long) -> Unit,
    val next: () -> Unit,
    val previous: () -> Unit,
)

// Compose draws no frames in the background, so nothing here may wait for a recomposition.
internal class PlaybackOwner(
    private val publish: (MediaSessionState?) -> Unit,
    private val reactivateAudio: () -> Unit = {},
    private val keepsVideoInBackground: () -> Boolean = { false },
) {
    private var playback: OwnedPlayback? = null
    private var described: MediaSessionState? = null
    private var upNext = false
    private var controls: PlaybackControls? = null
    private var wanted: Boolean? = null
    private var finished = false
    private var failureHeld = false
    private var seekRequest = 0
    private val interruption = PlaybackInterruptionHandler(
        play = { setPlaying(true, tellController = true) },
        pause = { setPlaying(false, tellController = true) },
    )
    var seekTarget: Long? = null
        private set
    var speed = 1.0
        private set
    var backgrounded = false
        private set

    private val playing: Boolean get() = wanted == true && !finished

    fun attach(controls: PlaybackControls) { this.controls = controls }

    fun release() {
        controls = null
        speed = 1.0
        describe(null)
    }

    // With Up Next open, a finished title keeps its entry so that Next stays within reach.
    fun describe(state: MediaSessionState?, upNext: Boolean = false) {
        described = state
        this.upNext = upNext
        refresh()
    }

    fun open(playback: OwnedPlayback) {
        reset()
        this.playback = playback
        playback.player.showVideo(!backgrounded || keepsVideoInBackground())
        refresh()
    }

    fun close(playback: OwnedPlayback) {
        if (this.playback !== playback) return
        this.playback = null
        reset()
    }

    private fun reset() {
        wanted = null
        finished = false
        failureHeld = false
        seekTarget = null
        seekRequest++
        interruption.forget()
    }

    fun observe(playback: OwnedPlayback, fact: PlayerFact) {
        if (this.playback !== playback) return playback.report(fact)
        when {
            fact == PlayerFact.Failed && backgrounded -> { finished = true; failureHeld = true }
            fact is PlayerFact.Status && fact.name == "Ended" -> { finished = true; wanted = false; playback.report(fact) }
            else -> playback.report(fact)
        }
        refresh()
    }

    fun compose(playback: OwnedPlayback, paused: Boolean) {
        if (this.playback !== playback) return
        if (wanted == paused) interruption.forget()
        setPlaying(!paused, tellController = false)
    }

    fun changeSpeed(value: Double) {
        speed = value.coerceIn(0.25, 2.0)
        playback?.player?.let { if (it.rate != 0.0) it.play(speed) }
        refresh()
    }

    fun seekTo(positionMillis: Long) {
        val playback = playback ?: return
        val target = positionMillis.coerceAtLeast(0)
        if (seekTarget == target && !playback.reopensToSeek) return
        if (!failureHeld) finished = false
        val request = ++seekRequest
        seekTarget = target
        playback.player.seekTo(target) {
            if (request == seekRequest) { seekTarget = null; refresh() }
        }
        refresh()
    }

    fun command(command: MediaRemoteCommand, eventPositionMillis: Long? = null, seekPhase: MediaSeekPhase? = null): Boolean {
        val state = shownState() ?: return false
        val intent = mediaCommandIntent(command, state.playing, state.position?.positionMillis ?: 0L, state.position?.durationMillis,
            eventPositionMillis, state.actions, seekPhase) ?: return false
        when (intent) {
            MediaRemoteIntent.Ignore -> Unit
            MediaRemoteIntent.Play -> { interruption.forget(); setPlaying(true, tellController = true) }
            MediaRemoteIntent.Pause -> { interruption.forget(); setPlaying(false, tellController = true) }
            is MediaRemoteIntent.SeekTo -> { seekTo(intent.positionMillis); controls?.sought?.invoke(intent.positionMillis) }
            MediaRemoteIntent.Next -> controls?.next?.invoke()
            MediaRemoteIntent.Previous -> controls?.previous?.invoke()
        }
        return true
    }

    fun enteredBackground() {
        backgrounded = true
        if (!keepsVideoInBackground()) playback?.player?.showVideo(false)
        refresh()
    }

    fun enteringForeground() {
        backgrounded = false
        playback?.player?.showVideo(true)
        if (failureHeld) { failureHeld = false; playback?.report?.invoke(PlayerFact.Failed) }
        refresh()
    }

    // iOS tells an app that it was suspended only once it runs again, when the viewer may already have pressed play.
    fun interruptionBegan(appWasSuspended: Boolean = false) {
        if (!appWasSuspended) interruption.began(playing)
    }

    fun interruptionEnded(shouldResume: Boolean) = interruption.ended(shouldResume)

    fun audioRouteLost() = interruption.routeLost(playing)

    fun playerStoppedByItself() {
        if (playing && playback?.player?.rate == 0.0) setPlaying(false, tellController = true)
    }

    fun refresh() = publish(shownState())

    private fun setPlaying(play: Boolean, tellController: Boolean) {
        val playback = playback ?: return
        val player = playback.player
        if (failureHeld || finished && !play) return
        if (wanted == play && (player.rate != 0.0) == play) return
        if (play && wanted == false) reactivateAudio()
        wanted = play
        if (play) { finished = false; player.play(speed) } else player.pause()
        if (tellController) controls?.setPaused?.invoke(!play)
        playback.report(PlayerFact.Status(if (play) "Playing" else "Paused"))
        refresh()
    }

    private fun shownState(): MediaSessionState? {
        val described = described ?: return null
        val playback = playback ?: return described.copy(position = null, actions = described.actions intersect TitleSteps)
        if (finished) return if (!upNext) null else described.copy(playing = false,
            position = described.position?.let { it.copy(positionMillis = it.durationMillis, playbackRate = 0.0) },
            actions = described.actions intersect TitleSteps)
        val player = playback.player
        val duration = if (playback.live) null else (player.durationMillis ?: described.position?.durationMillis)?.takeIf { it > 0 }
        return described.copy(
            playing = player.rate != 0.0,
            position = duration?.let {
                MediaSessionPosition((seekTarget ?: player.positionMillis).coerceIn(0, it), it, if (player.advancing) player.rate else 0.0)
            },
        )
    }
}

private val TitleSteps = setOf(MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack)
