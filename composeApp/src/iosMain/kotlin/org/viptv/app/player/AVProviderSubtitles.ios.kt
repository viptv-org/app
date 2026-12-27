@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import kotlinx.coroutines.*
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import org.viptv.app.connection.subtitleMode
import platform.AVFoundation.*
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH

internal class AVProviderSubtitles(private val player: AVPlayer, private val input: PlaybackInput,
    private val scope: CoroutineScope, private val captions: AVCaptionLayer, private val embeddedChanged: () -> Unit,
    private val observe: (PlayerFact) -> Unit) {
    private var timeline: SidecarCueTimeline<String>? = null
    private var desired: String? = null
    private var pending: String? = null
    private var touched = false
    private var closed = false
    private var generation = 0L
    private var job: Job? = null
    private var reported: PlaybackTracks? = null
    private var audioSelection: AVMediaSelectionOption? = null
    private val attempted = mutableSetOf<String>()
    private var automaticDecision: String? = null

    private fun group(kind: PlaybackTrackKind) = player.currentItem?.asset?.mediaSelectionGroupForMediaCharacteristic(
        if (kind == PlaybackTrackKind.Audio) AVMediaCharacteristicAudible else AVMediaCharacteristicLegible)

    fun refresh() {
        if (closed) return
        val item = player.currentItem ?: return
        val selectedAudio = group(PlaybackTrackKind.Audio)?.let { item.currentMediaSelection.selectedMediaOptionInMediaSelectionGroup(it) }
        if (selectedAudio != audioSelection) {
            audioSelection = selectedAudio
            if (!touched) { clear(); automaticDecision = null; attempted.clear() }
        }
        if (desired != null) group(PlaybackTrackKind.Subtitle)?.let { group ->
            if (item.currentMediaSelection.selectedMediaOptionInMediaSelectionGroup(group) != null) item.selectMediaOption(null, group)
        }
        val tracks = PlaybackTracks(options(PlaybackTrackKind.Audio), options(PlaybackTrackKind.Subtitle) + input.providerTracks(desired))
        if (tracks != reported) {
            val previous = reported?.subtitles?.firstOrNull { it.selected && !it.fromProvider }?.id
            val next = tracks.subtitles.firstOrNull { it.selected && !it.fromProvider }?.id
            // The first inventory may arrive after a cue from the current item.
            if (reported != null && previous != next) embeddedChanged()
            input.reportTimingTracks(tracks)
            reported = tracks
            observe(PlayerFact.Tracks(tracks))
        }
        if (!touched && desired == null && pending == null && item.status == AVPlayerItemStatusReadyToPlay) {
            val preferences = input.automaticSubtitles.value
            val provider = preferredProviderSubtitle(input, input.providerSubtitles.value)
            val embedded = options(PlaybackTrackKind.Subtitle)
            val decision = "${preferences.subtitleMode}:${selectedAudioIdentity()}:${embedded.map { it.id to it.language }}:${input.providerSubtitles.value.map { it.id }}"
            if (automaticDecision != decision) {
                automaticDecision = decision
                val choice = subtitleModeChoice(preferences.subtitleMode, preferences.preferred_audio_language,
                    preferences.preferred_subtitle_language, selectedAudio?.extendedLanguageTag,
                    embedded.map { track -> SubtitleModeTrack(track.id, track.language, name = track.label) })
                group(PlaybackTrackKind.Subtitle)?.let { group ->
                    val wanted = choice?.key?.let { group.options[it] as AVMediaSelectionOption }
                    if (item.currentMediaSelection.selectedMediaOptionInMediaSelectionGroup(group) != wanted) item.selectMediaOption(wanted, group)
                }
                if (choice != null) captions.showEmbedded()
                else if (embedded.isNotEmpty() || preferences.subtitleMode == "never") captions.hide()
                val eligible = subtitleModeEnabled(preferences.subtitleMode, preferences.preferred_audio_language, selectedAudio?.extendedLanguageTag)
                if (choice == null && eligible && provider != null && provider.id !in attempted) attach(provider.id, false)
            }
        }
    }

    private fun options(kind: PlaybackTrackKind): List<PlaybackTrack> {
        val item = player.currentItem ?: return emptyList()
        val group = group(kind) ?: return emptyList()
        val selected = item.currentMediaSelection.selectedMediaOptionInMediaSelectionGroup(group)
        return group.options.mapIndexed { index, value ->
            val option = value as AVMediaSelectionOption
            val chosen = selected == option && (kind == PlaybackTrackKind.Audio || desired == null)
            if (kind == PlaybackTrackKind.Audio) audioTrack(index, index + 1, option.displayName, option.extendedLanguageTag, null, chosen)
            else embeddedSubtitleTrack(index, index + 1, option.displayName, option.extendedLanguageTag, chosen, forced = false, default = false)
        }
    }

    fun select(kind: PlaybackTrackKind, id: Int?, restore: Long? = null) {
        if (!input.permitsProviderRestore(restore, input.providerSubtitle(id)?.id)) return
        if (kind == PlaybackTrackKind.Subtitle) {
            touched = true
            val candidate = input.providerSubtitle(id)
            if (candidate != null) { attach(candidate.id, true, restore); return }
        }
        val item = requireNotNull(player.currentItem)
        val group = group(kind)
        if (id != null) require(group != null && id >= 0 && id < group.options.size)
        if (kind == PlaybackTrackKind.Subtitle) clear()
        group?.let { item.selectMediaOption(id?.let { index -> it.options[index] as AVMediaSelectionOption }, it) }
        if (kind == PlaybackTrackKind.Subtitle) {
            if (id != null) captions.selectEmbedded() else captions.hide()
        } else input.subtitleSync.discontinuity()
        refresh()
    }

    fun sourcesChanged() {
        if ((desired ?: pending)?.let { id -> input.providerSubtitles.value.none { it.id == id } } == true) clear()
        refresh()
    }

    private fun attach(id: String, chosen: Boolean, restore: Long? = null) {
        attempted += id
        val operation = ++generation
        job?.cancel()
        pending = id
        job = scope.launch {
            try {
                val bytes = withTimeoutOrNull(8_000) { input.loadProviderSubtitle(id, restore) } ?: error("Subtitle load timed out")
                val exact = input.authorizedTimingRelease.timingReleaseToken() != null &&
                    input.gatewayAudioIdentity?.verifiedOutput == true && bytes.isNotEmpty() && bytes.size <= GATEWAY_CAPTION_BYTES
                val (parsed, digest) = withContext(Dispatchers.Default) {
                    parseProviderTextCues(bytes) to if (exact) iosCaptionDigest(bytes) else null
                }
                ensureActive()
                if (closed || generation != operation || !input.permitsProviderRestore(restore, id) ||
                    input.providerSubtitles.value.none { it.id == id }) return@launch
                group(PlaybackTrackKind.Subtitle)?.let { player.currentItem?.selectMediaOption(null, it) }
                timeline = parsed
                if (digest != null) input.identifyProviderTiming(id, digest)
                desired = id
                captions.showExternal()
                refresh()
                input.providerCueTiming(id, parsed.intervals())
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (!closed && generation == operation) input.controlFailed(PlaybackControl.Track, error.controlCause(), if (chosen) observe else null)
            } finally { if (generation == operation) { pending = null; job = null } }
        }
    }

    fun render(titleUs: Long): Boolean {
        val sidecar = timeline ?: return false
        if (captions.onExternalScreen) return true
        var request = input.subtitleSync.renderTiming(titleUs)
        var cues = sidecar.cuesAt(request.timing.subtitleTimeUs(titleUs))
        if (cues.isEmpty()) {
            request = input.subtitleSync.renderTiming(titleUs, cueGap = true)
            cues = sidecar.cuesAt(request.timing.subtitleTimeUs(titleUs))
        }
        captions.setExternal(cues.joinToString("\n"))
        input.subtitleSync.rendered(request, titleUs)
        return true
    }

    private fun selectedAudioIdentity() = group(PlaybackTrackKind.Audio)?.options?.indexOf(audioSelection).toString()

    private fun clear() {
        generation++
        job?.cancel(); job = null; pending = null
        timeline = null; desired = null
        captions.clearExternal()
        input.subtitleSync.select(null)
    }

    fun close() { closed = true; clear() }
}


internal fun iosCaptionDigest(bytes: ByteArray): String =
    ByteArray(CC_SHA256_DIGEST_LENGTH).apply {
        usePinned { destination ->
            bytes.usePinned { source ->
                checkNotNull(CC_SHA256(if (bytes.isEmpty()) null else source.addressOf(0), bytes.size.toUInt(),
                    destination.addressOf(0).reinterpret()))
            }
        }
    }.toHexString()
