package org.viptv.app.player

// Positions are on the title clock.
internal interface OwnedPlayer {
    val rate: Double
    val advancing: Boolean
    val positionMillis: Long
    val durationMillis: Long?
    fun play(speed: Double)
    fun changeSpeed(speed: Double) { if (rate != 0.0) play(speed) }
    fun pause()
    fun seekTo(positionMillis: Long, settled: () -> Unit)
    fun showVideo(visible: Boolean)
}

internal class OwnedPlayback(
    val player: OwnedPlayer,
    val live: Boolean = false,
    val reopensToSeek: Boolean = false,
    val speed: Double = 1.0,
    val report: (PlayerFact) -> Unit,
)

internal class PlaybackControls(
    val setPaused: (Boolean) -> Unit,
    val sought: (Long) -> Unit,
    val next: () -> Unit,
    val previous: () -> Unit,
    val savePosition: () -> Unit = {},
    val touched: () -> Unit = {},
)

// Compose draws no frames in the background, so nothing here may wait for a recomposition.
internal class PlaybackOwner(
    private val publish: (MediaSessionState?) -> Unit,
    private val reactivateAudio: () -> Unit = {},
    private val keepsVideoInBackground: () -> Boolean = { false },
    private val silence: () -> Unit = {},
) {
    private var playback: OwnedPlayback? = null
    private var described: MediaSessionState? = null
    private var upNext = false
    private var controls: PlaybackControls? = null
    private var wanted: Boolean? = null
    private var finished = false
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

    val playing: Boolean get() = wanted == true && !finished

    fun attach(controls: PlaybackControls) { this.controls = controls }

    fun release() {
        controls = null
        speed = 1.0
        describe(null)
    }

    fun describe(state: MediaSessionState?, upNext: Boolean = false) {
        described = state
        this.upNext = upNext
        refresh()
    }

    fun open(playback: OwnedPlayback) {
        reset()
        speed = if (playback.live) 1.0 else playback.speed.coerceIn(0.25, 2.0)
        this.playback = playback
        placeVideo()
        refresh()
    }

    fun placeVideo() { playback?.player?.showVideo(!backgrounded || keepsVideoInBackground()) }

    fun close(playback: OwnedPlayback) {
        if (this.playback !== playback) return
        this.playback = null
        reset()
    }

    private fun reset() {
        wanted = null
        finished = false
        seekTarget = null
        seekRequest++
        interruption.forget()
    }

    fun observe(playback: OwnedPlayback, fact: PlayerFact) {
        if (this.playback !== playback) return playback.report(fact)
        when {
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
        playback?.player?.changeSpeed(speed)
        refresh()
    }

    fun seekTo(positionMillis: Long) {
        val playback = playback ?: return
        val target = positionMillis.coerceAtLeast(0)
        if (seekTarget == target && !playback.reopensToSeek) return
        finished = false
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
        placeVideo()
        refresh()
    }

    fun enteringForeground() {
        backgrounded = false
        placeVideo()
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

    // The system also plays and pauses: from its picture in picture window and the remote of an AirPlay TV.
    fun playerMoved() {
        val player = playback?.player ?: return silence()
        val moving = player.rate != 0.0
        if (wanted == null || moving == playing || !moving && player.atEnd) return refresh()
        interruption.forget()
        setPlaying(moving, tellController = true)
        controls?.touched?.invoke()
    }

    fun windowClosed() {
        interruption.forget()
        if (playing) setPlaying(false, tellController = true) else controls?.savePosition?.invoke()
    }

    fun refresh() = publish(shownState())

    private fun setPlaying(play: Boolean, tellController: Boolean) {
        val playback = playback ?: return
        val player = playback.player
        if (finished && !play) return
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

private val OwnedPlayer.atEnd: Boolean get() = durationMillis?.let { positionMillis >= it - EndMillis } == true

private const val EndMillis = 1_000L

private val TitleSteps = setOf(MediaSessionAction.NextTrack, MediaSessionAction.PreviousTrack)
