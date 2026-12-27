package org.viptv.app.features.player

import androidx.compose.runtime.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.viptv.app.player.*
import org.viptv.engine.wire.Card
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds

internal const val MediaSkipMillis = 10_000L
internal const val ScrubCommitMillis = 1_000L

internal class TvPlayerState(input: PlaybackInput?, initial: List<PlayerFact>, scene: TvPlayerScene, title: Card? = null, val upNext: UpNext = UpNext()) {
    var rendering: PlaybackInput? = input
    private val inputLive = input?.live == true
    private val titleLive = isLiveChannelTitle(title)
    val live: Boolean get() = inputLive || (titleLive && duration == null)
    val commands = MutableSharedFlow<PlayerCommand>(extraBufferCapacity = 16)
    var position by mutableLongStateOf(input?.let { it.positionMillis + it.timelineOffsetMillis } ?: 0)
    var duration by mutableStateOf<Long?>(input?.believedMillis)
    var buffered by mutableStateOf(emptyList<BufferedRange>())
    var tracks by mutableStateOf(PlaybackTracks())
    var buffering by mutableStateOf(input != null || scene == TvPlayerScene.Buffer)
    var hasPresented by mutableStateOf(input == null && scene != TvPlayerScene.Buffer)
    private var seekTarget: Long? = null
    private var seekStarted = TimeSource.Monotonic.markNow()
    var failed by mutableStateOf(scene == TvPlayerScene.Error)
    var visible by mutableStateOf(scene !in listOf(TvPlayerScene.Skip, TvPlayerScene.Buffer, TvPlayerScene.Error))
    var showTracks by mutableStateOf(scene == TvPlayerScene.Tracks)
    var sync by mutableStateOf<SyncKind?>(null)
    var restoreTiming by mutableStateOf<SyncKind?>(null)
    var restoreTrackSettings by mutableStateOf(false)
    val syncFocus = SyncFocusMemory()
    fun dismissTiming() {
        restoreTiming = sync
        restoreTrackSettings = false
        sync = null
        showTracks = true
    }
    val showNext: Boolean get() = upNext.episode != null
    var showEpisodes by mutableStateOf(false)
    val episodesFocus = androidx.compose.ui.focus.FocusRequester()
    val episodeMemory = EpisodePickerMemory()
    var restoreEpisodesFocus by mutableStateOf(false)
    fun dismissEpisodes() {
        showEpisodes = false
        restoreEpisodesFocus = true
        reveal()
    }
    val ended: Boolean get() = upNext.ended
    var progressed by mutableStateOf(false)
    var scrub by mutableStateOf<Long?>(if (scene == TvPlayerScene.Scrub) 1300000 else null)
    var scrubSteps by mutableIntStateOf(0)
    var timelineFocused by mutableStateOf(false)
    var rootFocused by mutableStateOf(false)
    var focusAudio by mutableStateOf(false)
    var dismissTracks: (() -> Unit)? = null
    var interaction by mutableIntStateOf(0)
    var controlError by mutableStateOf<String?>(null)
    var pendingSubtitle by mutableStateOf<SubtitleSelection?>(null)
    var subtitleError by mutableStateOf<SubtitleSelection?>(null)
    var pendingAudio by mutableStateOf<Int?>(null)
    var audioError by mutableStateOf<Int?>(null)
    val presses = TrackPanelPresses()
    var undecodable by mutableStateOf(false)
    val autoSkip = SegmentAutoSkip()
    private var lastPosition = position
    private var advancingTicks = 0
    init {
        upNext.opened = { showTracks = false; showEpisodes = false; scrub = null }
        initial.forEach(::observe)
    }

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
                duration = fact.durationOr(duration, rendering)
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
            is PlayerFact.Properties, is PlayerFact.Startup, is PlayerFact.Working, PlayerFact.Stuck -> Unit
            is PlayerFact.Status -> {
                buffering = fact.name in PlaybackWaitingStatuses
                upNext.status(fact.name == "Ended")
            }
            is PlayerFact.Presentation -> { hasPresented = true; buffering = false; undecodable = false }
            PlayerFact.Failed, PlayerFact.Undecodable, is PlayerFact.CutShort -> if (live) buffering = true else if (fact != PlayerFact.Undecodable) {
                buffering = false; failed = true
            } else { buffering = false; undecodable = true }
            is PlayerFact.ControlFailed -> when {
                fact.control == PlaybackControl.Track && pendingSubtitle != null -> { subtitleError = pendingSubtitle; pendingSubtitle = null }
                fact.control == PlaybackControl.Track && pendingAudio != null -> { audioError = pendingAudio; pendingAudio = null }
                else -> { if (fact.control == PlaybackControl.Seek) seekTarget = null; controlError = fact.control.errorCopy }
            }
        }
    }
    fun restart() { failed = false; undecodable = false }
    fun comeBack(viewing: Viewing) {
        if (viewing.returnToTrackSettings) {
            restoreTrackSettings = true
            sync = viewing.returnToSync
            showTracks = viewing.returnToSync == null
        }
        if (viewing.returnToEpisodePicker) showEpisodes = true
    }
    fun closePanels() {
        showTracks = false
        showEpisodes = false
        sync = null
        restoreTiming = null
        restoreTrackSettings = false
        restoreEpisodesFocus = false
        scrub = null
        upNext.stop()
        autoSkip.notice = null
    }
    fun keepWatching() { upNext.dismiss(); visible = false }
    fun reveal(audio: Boolean = false) { focusAudio = audio; visible = true; interaction++ }
    fun send(command: PlayerCommand, preview: ((PlayerCommand) -> Unit)?, chosen: Boolean = !command.isAutomatic) {
        if (live && command is PlayerCommand.Seek) return
        if (command is PlayerCommand.Seek) {
            seekTarget = command.positionMillis; position = command.positionMillis
            seekStarted = TimeSource.Monotonic.markNow()
            rendering?.place?.sought(command.positionMillis, chosen)
            if (!command.automatic) { autoSkip.seeked(command.positionMillis); upNext.seeked(command.positionMillis) }
        }
        commands.tryEmit(command); preview?.invoke(command); interaction++; if (!command.isAutomatic) controlError = null
    }
    fun chooseSubtitle(id: Int?, preview: ((PlayerCommand) -> Unit)?) {
        if (pendingSubtitle != null || pendingAudio != null) return
        rendering?.viewerChoseTrack(PlaybackTrackKind.Subtitle, id)
        val selection = SubtitleSelection.of(id)
        pendingSubtitle = selection.takeUnless { it.resolved(tracks) }
        subtitleError = null; controlError = null
        send(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, id), preview)
    }
    fun chooseAudio(id: Int, preview: ((PlayerCommand) -> Unit)?) {
        if (pendingAudio != null || pendingSubtitle != null || tracks.audio.any { it.id == id && it.selected }) return
        rendering?.viewerChoseTrack(PlaybackTrackKind.Audio, id)
        pendingAudio = id; audioError = null; controlError = null
        send(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, id), preview)
    }
    fun step(direction: Int) {
        if (live) return
        val length = duration?.takeIf { it > 0 }
        val increment = if (length != null && length < 60000) 1000L else MediaSkipMillis
        scrub = seekLanding((scrub ?: position) + direction * increment, position, rendering.seekLimit(length))
        scrubSteps++
        reveal()
    }
    fun commit(preview: ((PlayerCommand) -> Unit)?) {
        scrub?.let { send(PlayerCommand.Seek(it), preview) }; scrub = null
    }
    fun skip(deltaMillis: Long, preview: ((PlayerCommand) -> Unit)? = null) {
        if (live) return
        scrub = null
        reveal()
        send(PlayerCommand.Seek(seekLanding(position + deltaMillis, position, rendering.seekLimit(duration))), preview)
    }
    fun skip(range: TvSkipRange, preview: ((PlayerCommand) -> Unit)? = null) {
        if (seekTarget == null) send(PlayerCommand.Seek(seekLanding(range.endMillis, position, rendering.seekLimit(duration))), preview, chosen = false)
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
            sync != null -> dismissTiming()
            showTracks -> dismissTracks?.invoke() ?: run { showTracks = false }
            showEpisodes -> dismissEpisodes()
            upNext.asking -> { close(); return false }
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
