package org.viptv.app.cast

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.player.seekLanding
import org.viptv.app.state.titlePositionMillis
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.SourceCandidate

internal interface CastHost {
    val profileId: String?
    val server: ServerIdentity?
    val senderName: String
    suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean): CastLease?
    suspend fun channelSource(target: CastTarget): SourceCandidate?
    fun chooseSource(target: CastTarget)
    fun playHere(target: CastTarget, positionMillis: Long?)
    fun started(target: CastTarget)
    fun refusal(error: Exception): String?
    fun connected() {}
    fun ended() {}
}

internal val defaultReceiverFacts: JsonObject = buildJsonObject {
    put("kind", "cast_receiver")
    putJsonArray("containers") { add("hls_fmp4"); add("hls_ts"); add("mp4") }
    putJsonArray("video") { addJsonObject { put("codec", "h264"); put("max_height", 1080) } }
    putJsonArray("audio_codecs") { add("aac") }
    putJsonArray("text_formats") { add("webvtt") }
}

internal val defaultMediaReceiverFacts: JsonObject = buildJsonObject {
    put("kind", "cast_receiver")
    putJsonArray("containers") { add("hls_fmp4"); add("mp4") }
    putJsonArray("video") { addJsonObject { put("codec", "h264"); put("max_height", 1080) } }
    putJsonArray("audio_codecs") { add("aac") }
    putJsonArray("text_formats") { add("webvtt") }
}

internal fun castClientFacts(receiver: JsonObject?): JsonObject = buildJsonObject {
    (receiver ?: defaultReceiverFacts).forEach { (key, value) -> if (key != "platform" && key != "can_play_direct") put(key, value) }
    put("kind", "cast_receiver")
}

private class OwnCast(val target: CastTarget, val profileId: String?, val server: ServerIdentity?)

private val unplayableCodes = setOf("gateway_encoder_capacity", "delivery_unsupported")

internal class CastController(
    private val scope: CoroutineScope,
    private val host: CastHost,
    private val settleMillis: Long = 600L,
    private val disconnectedMillis: Long = 30_000L,
    private val factsWaitMillis: Long = 3_000L,
    private val noticeMillis: Long = 4_000L,
    private val progressMillis: Long = 15_000L,
) {
    private val mutable = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = mutable.asStateFlow()
    private var sender: CastSender = NoCastSender
    private var senderJob: Job? = null
    private val facts = MutableStateFlow<JsonObject?>(null)
    private var lease: CastLease? = null
    private var clock: CastClock? = null
    private var admission: Job? = null
    private var dismissal: Job? = null
    private var noticeJob: Job? = null
    private var reconnecting = false
    private var lastCast: OwnCast? = null
    private var defaultReceiver = false
    private var holding: Job? = null
    private var awaitingFrame: CastLease? = null

    fun attach(next: CastSender, defaultReceiver: Boolean = false) {
        this.defaultReceiver = defaultReceiver
        if (next === sender) return
        senderJob?.cancel()
        senderJob = null
        sender = next
        facts.value = null
        if (next === NoCastSender) {
            linkChanged(CastLink.None)
            return
        }
        senderJob = scope.launch {
            launch { next.link.collect(::linkChanged) }
            next.events.collect(::received)
        }
    }

    val placeToReopen: Long? get() = mutable.value.session?.takeUnless { it.target.live }?.let { clock?.placeToReopen ?: it.positionMillis }

    fun choose() = sender.choose()

    fun cast(target: CastTarget, positionMillis: Long? = null, channels: List<CastTarget> = emptyList()): Boolean {
        val device = (mutable.value.link as? CastLink.Connected)?.device ?: return false
        dismissal?.cancel()
        lastCast = OwnCast(target, host.profileId, host.server)
        val previous = mutable.value.session
        mutable.update { it.copy(expanded = true, session = CastSession(device, target, positionMillis = positionMillis,
            durationMillis = target.card.metadata?.runtime_minutes?.times(60_000),
            volume = previous?.volume ?: 1f, muted = previous?.muted ?: false,
            channels = channels.ifEmpty { previous?.channels.orEmpty() })) }
        admit(target, positionMillis, settleMillis = 0)
        return true
    }

    fun expand() = mutable.update { it.copy(expanded = it.session != null) }
    fun collapse() = mutable.update { it.copy(expanded = false) }

    fun channelUp() = stepChannel(1)
    fun channelDown() = stepChannel(-1)

    private fun stepChannel(step: Int) {
        val session = mutable.value.session ?: return
        val channels = session.channels.takeIf { it.isNotEmpty() } ?: return
        val index = channels.indexOfFirst { it.channelId == session.target.channelId }
        val next = channels[(((if (index < 0) 0 else index) + step) % channels.size + channels.size) % channels.size]
        mutable.update { it.copy(session = session.copy(target = next, phase = CastPhase.Preparing, positionMillis = null)) }
        admit(next, null, settleMillis)
    }

    fun pickChannel(target: CastTarget) {
        val session = mutable.value.session ?: return
        mutable.update { it.copy(session = session.copy(target = target, phase = CastPhase.Preparing, positionMillis = null)) }
        admit(target, null, settleMillis = 0)
    }

    fun retry() {
        val session = mutable.value.session ?: return
        val place = placeToReopen
        mutable.update { it.copy(session = session.copy(phase = CastPhase.Preparing, positionMillis = place)) }
        admit(session.target, place, settleMillis = 0)
    }

    fun nextChannel() = channelUp()

    fun togglePlaying() {
        val session = mutable.value.session ?: return
        if (session.playing) sender.pause() else sender.play()
        mutable.update { it.copy(session = session.copy(playing = !session.playing)) }
    }

    fun seekBy(deltaMillis: Long) {
        val session = mutable.value.session ?: return
        val position = session.positionMillis ?: 0
        seekTo(seekLanding(position + deltaMillis, position, session.durationMillis))
    }

    fun seekTo(positionMillis: Long) {
        val session = mutable.value.session ?: return
        val playing = clock
        val reopens = playing?.reaches(positionMillis) != true && (session.phase == CastPhase.Preparing || session.phase == CastPhase.Playing)
        mutable.update { it.copy(session = session.copy(positionMillis = positionMillis, phase = if (reopens) CastPhase.Preparing else session.phase)) }
        if (reopens) admit(session.target, positionMillis, settleMillis) else playing?.seek(positionMillis)?.let(sender::seek)
    }

    fun volume(level: Float) {
        val session = mutable.value.session ?: return
        val value = level.coerceIn(0f, 1f)
        sender.volume(value)
        mutable.update { it.copy(session = session.copy(volume = value, muted = false)) }
    }

    fun toggleMuted() {
        val session = mutable.value.session ?: return
        sender.mute(!session.muted)
        mutable.update { it.copy(session = session.copy(muted = !session.muted)) }
    }

    fun selectTrack(track: CastTrack) {
        val session = mutable.value.session ?: return
        if (track.image) return
        val tracks = session.tracks.map { if (it.text == track.text) it.copy(active = it.id == track.id) else it }
        sender.tracks(tracks.filter { it.active }.map { it.id })
        mutable.update { it.copy(session = session.copy(tracks = tracks)) }
    }

    fun chooseAnotherSource() {
        val target = mutable.value.session?.target ?: return
        host.chooseSource(target)
    }

    fun stop() {
        val session = mutable.value.session
        val ending = session != null
        val last = clock?.unsaved
        val keepAlive = lease?.keepAlive?.takeIf { defaultReceiver && session?.target?.live == false }
        if (last != null && keepAlive != null) scope.launch(NonCancellable) {
            runCatching { keepAlive.progress(last.positionMillis, last.durationMillis, ended = false) }
        }
        cancelWork()
        if (ending) sender.end()
        mutable.update { it.copy(session = null, expanded = false) }
        releaseLease()
        host.ended()
    }

    fun playHere() {
        val session = mutable.value.session ?: return
        val position = placeToReopen
        cancelWork()
        if (session.phase != CastPhase.Disconnected) lease?.let { sender.send(castRelease(it.playbackId)) } ?: sender.unload()
        mutable.update { it.copy(session = null, expanded = false) }
        releaseLease()
        host.playHere(session.target, position)
    }

    fun reconnect() {
        val session = mutable.value.session ?: return
        dismissal?.cancel()
        reconnecting = true
        mutable.update { it.copy(session = session.copy(phase = CastPhase.Preparing)) }
        sender.reconnect()
    }

    fun takeOver() {
        val own = lastCast?.takeIf { isOwn(it.profileId, it.server) }?.target
        val session = mutable.value.session ?: return
        if (own == null) { sender.unload(); mutable.update { it.copy(session = null, expanded = false) }; return }
        cast(own, null, session.channels)
    }

    fun leave() {
        cancelWork()
        sender.leave()
        mutable.update { it.copy(session = null, expanded = false) }
        host.ended()
    }

    fun dismissNotice() { noticeJob?.cancel(); mutable.update { it.copy(notice = null) } }

    private fun admit(target: CastTarget, positionMillis: Long?, settleMillis: Long) {
        admission?.cancel()
        clock = null
        awaitingFrame = null
        admission = scope.launch {
            if (settleMillis > 0) delay(settleMillis)
            val source = try { target.source ?: host.channelSource(target) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { failed(target, error); return@launch }
            if (source == null) { host.chooseSource(target); return@launch }
            if (target.source == null && showing(target))
                mutable.update { state -> state.copy(session = state.session?.copy(target = state.session.target.copy(source = source))) }
            val client = if (defaultReceiver) castClientFacts(defaultMediaReceiverFacts)
                else castClientFacts(facts.value ?: withTimeoutOrNull(factsWaitMillis) { facts.filterNotNull().first() })
            val next = try { host.admit(target, source, client, positionMillis, defaultReceiver) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { failed(target, error); return@launch }
            if (next == null) { if (showing(target)) host.chooseSource(target); return@launch }
            if (!showing(target)) { withContext(NonCancellable) { runCatching { next.release() } }; return@launch }
            val previous = lease
            lease = next
            val timing = CastClock(next.input, positionMillis ?: next.input.titlePositionMillis)
            if (!target.live) mutable.update { state -> state.copy(session = state.session?.let {
                it.copy(positionMillis = timing.startMillis, durationMillis = next.input.durationMillis ?: it.durationMillis) }) }
            if (defaultReceiver) hold(next, target)
            try {
                sender.load(load(target, next, timing))
                if (mutable.value.session?.phase == CastPhase.Playing) timing.showsPicture()
                clock = timing
                if (defaultReceiver) awaitingFrame = next
            }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { phase(CastPhase.Unplayable) }
            if (previous != null && previous !== next) withContext(NonCancellable) { runCatching { previous.release() } }
        }
    }

    private fun hold(held: CastLease, target: CastTarget) {
        val keepAlive = held.keepAlive ?: return
        holding?.cancel()
        holding = scope.launch {
            launch {
                while (true) {
                    delay(held.renewSeconds.coerceIn(1, 300) * 1_000)
                    try { keepAlive.renew() } catch (error: CancellationException) { throw error } catch (_: Exception) { }
                }
            }
            if (!target.live) while (true) {
                delay(progressMillis)
                val playing = clock?.takeIf { lease === held && mutable.value.session?.phase == CastPhase.Playing } ?: continue
                val progress = playing.unsaved ?: continue
                try { keepAlive.progress(progress.positionMillis, progress.durationMillis, ended = false); playing.saved(progress) }
                catch (error: CancellationException) { throw error } catch (_: Exception) { }
            }
        }
    }

    private fun isOwn(profileId: String?, server: ServerIdentity?): Boolean =
        profileId == host.profileId && server != null && host.server?.sameServer(server) == true

    private fun showing(target: CastTarget) = mutable.value.session?.target?.sameMedia(target) == true

    private fun failed(target: CastTarget, error: Exception) {
        if (!showing(target)) return
        val refusal = host.refusal(error)
        phase(when {
            (error as? org.viptv.app.connection.RemoteFailure)?.code in unplayableCodes -> CastPhase.Unplayable
            refusal != null -> CastPhase.Refused(refusal)
            target.live -> CastPhase.ChannelFailed
            else -> CastPhase.Unplayable
        })
    }

    private fun phase(phase: CastPhase) = mutable.update { state -> state.copy(session = state.session?.copy(phase = phase)) }

    private fun load(target: CastTarget, lease: CastLease, timing: CastClock): CastLoad = CastLoad(
        playbackId = lease.playbackId,
        url = lease.input.uri,
        mimeType = lease.input.mimeType ?: if (lease.input.uri.substringBefore('?').endsWith(".mp4")) "video/mp4" else "application/x-mpegurl",
        live = lease.input.live || target.live,
        title = target.heading,
        subtitle = target.programme?.title ?: target.card.subtitle,
        art = if (defaultReceiver) lease.art ?: target.art else target.art,
        positionMillis = timing.mediaStartMillis.takeUnless { target.live },
        durationMillis = timing.mediaLengthMillis,
        customData = if (defaultReceiver) JsonObject(emptyMap()) else lease.customData,
        defaultReceiver = defaultReceiver,
    )

    private fun linkChanged(link: CastLink) {
        val previous = mutable.value.link
        mutable.update { it.copy(link = link) }
        if (link is CastLink.Connected && previous !is CastLink.Connected) {
            if (!defaultReceiver) sender.send(castHello(host.senderName))
            host.connected()
            val session = mutable.value.session
            if (reconnecting && session != null) {
                reconnecting = false
                cast(session.target.copy(source = session.target.source), placeToReopen, session.channels)
            }
        }
        if (previous is CastLink.Connected && link !is CastLink.Connected) {
            facts.value = null
            if (link !is CastLink.Connecting) disconnected(otherSender = false)
        }
        if (reconnecting && link == CastLink.Available && previous is CastLink.Connecting) {
            reconnecting = false
            disconnected(otherSender = false)
        }
    }

    private fun received(event: CastEvent) {
        when (event) {
            is CastEvent.Facts -> facts.value = event.client
            is CastEvent.Status -> {
                val progress = clock?.read(event)
                mutable.update { state ->
                    val session = state.session ?: return@update state
                    state.copy(session = session.copy(
                        positionMillis = progress?.positionMillis ?: session.positionMillis,
                        durationMillis = progress?.durationMillis ?: session.durationMillis,
                        playing = event.playing ?: session.playing,
                        volume = event.volume ?: session.volume,
                        muted = event.muted ?: session.muted,
                        tracks = event.tracks ?: session.tracks))
                }
                if (event.playing == true && awaitingFrame != null && awaitingFrame === lease) {
                    awaitingFrame = null
                    received(CastEvent.FirstFrame(null))
                }
            }
            is CastEvent.FirstFrame -> {
                val session = mutable.value.session ?: return
                if (event.playbackId != null && event.playbackId != lease?.playbackId) return
                clock?.showsPicture()?.let(sender::seek)
                if (session.phase == CastPhase.Preparing) {
                    phase(CastPhase.Playing)
                    if (defaultReceiver) lease?.keepAlive?.let { keepAlive -> scope.launch { runCatching { keepAlive.firstFrame() } } }
                    host.started(session.target)
                }
            }
            is CastEvent.LoadFailed -> {
                if (event.playbackId != null && event.playbackId != lease?.playbackId) return
                val session = mutable.value.session ?: return
                phase(if (session.target.live) CastPhase.ChannelFailed else CastPhase.Unplayable)
            }
            is CastEvent.PlayingFor -> {
                if (event.playbackId != null && event.playbackId == lease?.playbackId) {
                    if (event.playing) received(CastEvent.FirstFrame(event.playbackId))
                    return
                }
                if (isOwn(event.profileId, event.server)) return
                val device = mutable.value.link.device ?: return
                val other = CastTarget(Card(org.viptv.engine.wire.MediaIdentity(event.title, "other", emptyList()), provider_id = "", title = event.title, badges = emptyList()))
                cancelWork()
                releaseLease()
                mutable.update { it.copy(session = CastSession(device, other, CastPhase.OtherProfile(event.profileName, event.title),
                    channels = it.session?.channels.orEmpty()), expanded = true) }
            }
            CastEvent.Finished -> {
                val session = mutable.value.session ?: return
                if (session.target.live) return
                val last = clock?.progress
                val keepAlive = lease?.keepAlive?.takeIf { defaultReceiver }
                if (last != null && keepAlive != null) scope.launch(NonCancellable) {
                    runCatching { keepAlive.progress(last.durationMillis ?: last.positionMillis, last.durationMillis, ended = true) }
                }
                cancelWork()
                mutable.update { it.copy(session = null, expanded = false) }
                releaseLease()
                host.ended()
            }
            is CastEvent.Lost -> disconnected(event.otherSender)
            is CastEvent.LeaseLost -> {
                val current = lease ?: return
                if (event.playbackId != null && event.playbackId != current.playbackId) return
                val session = mutable.value.session ?: return
                lease = null
                stopClock()
                holding?.cancel(); holding = null
                scope.launch(NonCancellable) { runCatching { current.release() } }
                phase(when {
                    event.code in unplayableCodes -> CastPhase.Unplayable
                    session.target.live -> CastPhase.ChannelFailed
                    else -> CastPhase.Unplayable
                })
            }
            CastEvent.Ended -> {
                cancelWork()
                mutable.update { it.copy(session = null, expanded = false) }
                releaseLease()
                host.ended()
            }
            is CastEvent.ChannelStep -> if (mutable.value.session?.target?.live == true) stepChannel(event.step)
                else seekBy(event.step * 10_000L)
        }
    }

    private fun disconnected(otherSender: Boolean) {
        val session = mutable.value.session ?: return
        if (session.phase == CastPhase.Disconnected) return
        admission?.cancel()
        if (otherSender) notice("${session.device.name} is playing from another device")
        mutable.update { it.copy(session = session.copy(phase = CastPhase.Disconnected, playing = false)) }
        dismissal?.cancel()
        dismissal = scope.launch {
            delay(disconnectedMillis)
            if (mutable.value.session?.phase != CastPhase.Disconnected) return@launch
            mutable.update { it.copy(session = null, expanded = false) }
            releaseLease()
            host.ended()
        }
    }

    private fun notice(text: String) {
        noticeJob?.cancel()
        mutable.update { it.copy(notice = text) }
        noticeJob = scope.launch { delay(noticeMillis); mutable.update { it.copy(notice = null) } }
    }

    private fun cancelWork() {
        admission?.cancel(); admission = null
        dismissal?.cancel(); dismissal = null
        reconnecting = false
    }

    private fun stopClock() {
        val place = placeToReopen
        clock = null
        mutable.update { state -> state.copy(session = state.session?.copy(positionMillis = place)) }
    }

    private fun releaseLease() {
        holding?.cancel(); holding = null
        stopClock()
        val held = lease ?: return
        lease = null
        scope.launch(NonCancellable) { runCatching { held.release() } }
    }
}
