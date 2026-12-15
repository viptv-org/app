package org.viptv.app.features.player

import androidx.compose.runtime.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.player.*
import org.viptv.engine.wire.Card
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds

internal const val MediaSkipMillis = 10_000L
internal const val ScrubCommitMillis = 1_000L

internal class TvPlayerState(input: PlaybackInput?, initial: List<PlayerFact>, scene: TvPlayerScene, title: Card? = null) {
    private val inputLive = input?.live == true
    private val titleLive = isLiveChannelTitle(title)
    val live: Boolean get() = inputLive || (titleLive && duration == null)
    val commands = MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 16)
    var position by mutableLongStateOf(input?.let { it.positionMillis + it.timelineOffsetMillis } ?: 0)
    var duration by mutableStateOf<Long?>(input?.durationMillis)
    var buffered by mutableStateOf(emptyList<BufferedRange>())
    var tracks by mutableStateOf(PlaybackTracks())
    var subtitleSize by mutableFloatStateOf(1f)
    var buffering by mutableStateOf(input != null || scene == TvPlayerScene.Buffer)
    var hasPresented by mutableStateOf(input == null && scene != TvPlayerScene.Buffer)
    private var seekTarget: Long? = null
    private var seekStarted = TimeSource.Monotonic.markNow()
    var failed by mutableStateOf(scene == TvPlayerScene.Error)
    var visible by mutableStateOf(scene !in listOf(TvPlayerScene.Skip, TvPlayerScene.Buffer, TvPlayerScene.Error, TvPlayerScene.Next))
    var showTracks by mutableStateOf(scene == TvPlayerScene.Tracks)
    var sync by mutableStateOf<SyncKind?>(null)
    var showNext by mutableStateOf(scene == TvPlayerScene.Next)
    var stillAsking = false
    var showEpisodes by mutableStateOf(false)
    var ended by mutableStateOf(false)
    val upNext = UpNextDismissal()
    var progressed by mutableStateOf(false)
    var scrub by mutableStateOf<Long?>(if (scene == TvPlayerScene.Scrub) 1300000 else null)
    var scrubSteps by mutableIntStateOf(0)
    var timelineFocused by mutableStateOf(false)
    var rootFocused by mutableStateOf(false)
    var focusAudio by mutableStateOf(false)
    var dismissTracks: (() -> Unit)? = null
    var interaction by mutableIntStateOf(0)
    var interruptions by mutableIntStateOf(0)
    var controlError by mutableStateOf<String?>(null)
    var pendingSubtitle by mutableStateOf<SubtitleSelection?>(null)
    var subtitleError by mutableStateOf<SubtitleSelection?>(null)
    var pendingAudio by mutableStateOf<Int?>(null)
    var audioError by mutableStateOf<Int?>(null)
    var undecodable by mutableStateOf(false)
    val autoSkip = SegmentAutoSkip()
    private var lastPosition = position
    private var advancingTicks = 0
    init { initial.forEach(::observe) }

    fun checkFirstFrame(): Boolean {
        if (hasPresented || failed || undecodable) return false
        val moved = position != lastPosition
        lastPosition = position
        // Six ticks of advancing audio with no presented frame mean no pictures; a stalled clock is a slow start, not an undecodable stream.
        advancingTicks = if (moved && !buffering) advancingTicks + 1 else 0
        if (advancingTicks < 6) return false
        if (live) advancingTicks = 0 else undecodable = true
        return true
    }

    fun observe(fact: PlayerFact) {
        when (fact) {
            is PlayerFact.Progress -> {
                progressed = true
                duration = fact.durationMillis ?: duration
                val target = seekTarget
                if (target == null || kotlin.math.abs(fact.positionMillis - target) <= 1500 || seekStarted.elapsedNow() >= 10.seconds) {
                    position = fact.positionMillis; seekTarget = null
                }
            }
            is PlayerFact.Tracks -> {
                tracks = fact.options
                pendingSubtitle?.takeIf { it.resolved(fact.options) }?.let { pendingSubtitle = null }
                pendingAudio?.takeIf { id -> fact.options.audio.firstOrNull { it.selected }?.id == id }?.let { pendingAudio = null }
            }
            is PlayerFact.Buffered -> buffered = fact.ranges
            PlayerFact.ProbableErrorSlate -> Unit
            is PlayerFact.Properties -> subtitleSize = fact.subtitleSize
            is PlayerFact.Startup -> Unit
            is PlayerFact.Status -> {
                buffering = fact.name in PlaybackWaitingStatuses
                ended = fact.name == "Ended"
                upNext.status(ended)
            }
            is PlayerFact.Presentation -> { hasPresented = true; buffering = false; undecodable = false }
            PlayerFact.Failed, PlayerFact.Undecodable -> if (live) buffering = true else if (fact == PlayerFact.Failed) {
                buffering = false; failed = true
            } else { buffering = false; undecodable = true }
            is PlayerFact.ControlFailed -> when {
                fact.control == PlaybackControl.Track && pendingSubtitle != null -> { subtitleError = pendingSubtitle; pendingSubtitle = null }
                fact.control == PlaybackControl.Track && pendingAudio != null -> { audioError = pendingAudio; pendingAudio = null }
                else -> controlError = playbackControlErrorCopy
            }
        }
    }
    fun keepWatching() { showNext = false; visible = false; stillAsking = false; upNext.dismiss(ended) }
    fun playNext() { showNext = false; stillAsking = false; upNext.dismiss(ended = true) }
    fun offerNext(available: Boolean, due: Boolean) {
        if (showNext && !available) showNext = false
        else if (due && available && !live && !failed && !undecodable && !showNext) {
            showTracks = false; showEpisodes = false; scrub = null; showNext = true
        }
    }
    fun reveal(audio: Boolean = false) { focusAudio = audio; visible = true; interaction++ }
    fun send(command: PlayerCommand, preview: ((PlayerCommand) -> Unit)?) {
        if (live && command is PlayerCommand.Seek) return
        if (command is PlayerCommand.Seek) {
            seekTarget = command.positionMillis; position = command.positionMillis
            seekStarted = TimeSource.Monotonic.markNow()
            if (!command.automatic) { autoSkip.seeked(command.positionMillis); upNext.seeked(command.positionMillis) }
        }
        commands.tryEmit(command); preview?.invoke(command); interaction++; if (!command.isAutomatic) controlError = null
    }
    fun chooseSubtitle(id: Int?, preview: ((PlayerCommand) -> Unit)?) {
        pendingSubtitle = SubtitleSelection.of(id); subtitleError = null; controlError = null
        send(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, id), preview)
    }
    fun chooseAudio(id: Int, preview: ((PlayerCommand) -> Unit)?) {
        if (pendingAudio == id) return
        pendingAudio = id; audioError = null; controlError = null
        send(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, id), preview)
    }
    fun step(direction: Int) {
        if (live) return
        val length = duration?.takeIf { it > 0 } ?: return
        val increment = if (length < 60000) 1000L else 10000L
        scrub = ((scrub ?: position) + direction * increment).coerceIn(0, length)
        scrubSteps++
        reveal()
    }
    fun commit(preview: ((PlayerCommand) -> Unit)?) {
        scrub?.let { send(PlayerCommand.Seek(it), preview) }; scrub = null
    }
    fun skip(deltaMillis: Long, preview: ((PlayerCommand) -> Unit)? = null) {
        if (live) return
        val length = duration?.takeIf { it > 0 } ?: return
        scrub = null
        reveal()
        send(PlayerCommand.Seek((position + deltaMillis).coerceIn(0, length)), preview)
    }
    fun skip(range: TvSkipRange, preview: ((PlayerCommand) -> Unit)? = null) {
        if (seekTarget == null) send(PlayerCommand.Seek(range.endMillis), preview)
    }
    fun autoSkip(input: PlaybackInput?, segments: List<TvSkipRange>, enabled: (TvSkipRange) -> Boolean, preview: ((PlayerCommand) -> Unit)?) {
        val due = autoSkip.due(input, position, segments, enabled) ?: return
        if (seekTarget != null || live) return
        send(PlayerCommand.Seek(due.endMillis, automatic = true), preview)
        autoSkip.skipped(due)
    }
    fun undoSkip(range: TvSkipRange, preview: ((PlayerCommand) -> Unit)?) {
        autoSkip.undo(range)
        send(PlayerCommand.Seek(range.startMillis), preview)
    }
    fun back(close: () -> Unit, chromeDrawn: Boolean = true): Boolean {
        when {
            sync != null -> sync = null
            showTracks -> dismissTracks?.invoke() ?: run { showTracks = false }
            showEpisodes -> showEpisodes = false
            showNext && stillAsking -> { close(); return false }
            showNext -> keepWatching()
            scrub != null -> { scrub = null; reveal() }
            visible && chromeDrawn && !failed -> visible = false
            autoSkip.notice != null -> autoSkip.notice = null
            else -> { close(); return false }
        }
        interaction++
        return true
    }
}
