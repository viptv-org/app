package org.viptv.app.player

import java.security.MessageDigest
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.*
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.*
import org.viptv.app.connection.subtitleMode
import org.viptv.engine.wire.SubtitleCandidate

// Sidecars never replace the primary MediaSource: its rolling HLS origin and audio stay intact.
@UnstableApi
internal class Media3ProviderSubtitles(private val player: ExoPlayer, private val input: PlaybackInput,
    private val scope: CoroutineScope, private val tracks: Media3Tracks, private val captionStyle: Media3CaptionStyle,
    private val positionMillis: () -> Long,
    private val libass: Media3Libass? = null,
    private val parsers: SubtitleParser.Factory = Media3CleanedSubtitleParsers(),
    private val failed: (Throwable, Boolean) -> Unit) {
    private var job: Job? = null
    private var generation = 0L
    private var closed = false
    private var touched = false
    private var pending: String? = null
    private var desired: String? = null
    private class Sidecar(val timeline: SidecarCueTimeline<Cue>, val ass: ByteArray?, val digest: String, val canonical: ByteArray?)
    private val cache = linkedMapOf<String, Sidecar>()

    private fun rememberSidecar(id: String, sidecar: Sidecar) {
        cache.remove(id)
        cache[id] = sidecar
        if (cache.size > 4) cache.remove(cache.keys.first())
    }
    private var timeline: SidecarCueTimeline<Cue>? = null
    private var view: PlayerView? = null
    private var overlay: SubtitleView? = null
    // Drawn in place of PlayerView's own subtitle view so its cues stack too.
    private var embeddedLayer: SubtitleView? = null
    private var assLayer: AssLayer? = null
    private var clearanceTop: Int? = null
    private val ownerAt = IntArray(2)
    private val layerAt = IntArray(2)
    private val embeddedCues = object : Player.Listener {
        override fun onCues(cueGroup: CueGroup) { embeddedLayer?.let { captionStyle.show(it, cueGroup.cues) } }
    }
    private var shown: List<Cue>? = null
    private val ticker = scope.launch { while (isActive) { delay(25); render() } }
    init { player.addListener(embeddedCues) }

    fun bind(value: PlayerView?) {
        if (view === value) return
        view?.subtitleView?.visibility = View.VISIBLE
        layers().forEach { layer ->
            captionStyle.detach(layer)
            (layer.parent as? ViewGroup)?.removeView(layer)
        }
        assLayer?.let { (it.parent as? ViewGroup)?.removeView(it); it.close() }
        assLayer = null
        view = value
        overlay = value?.let { owner -> subtitleLayer(owner, requireNotNull(owner.overlayFrameLayout)) }
        // Same parent as PlayerView's own view: the video's frame, where positioned and bitmap cues belong.
        embeddedLayer = value?.let { owner -> owner.subtitleView?.let { builtIn ->
            builtIn.visibility = View.INVISIBLE
            subtitleLayer(owner, builtIn.parent as ViewGroup).also { captionStyle.show(it, player.currentCues.cues) }
        } }
        if (libass != null) assLayer = value?.subtitleView?.let { builtIn -> AssLayer(builtIn.context, ::assRequest, libass::fail).also { layer ->
            layer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            (builtIn.parent as ViewGroup).addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } }
        shown = null
        render()
    }

    private fun subtitleLayer(owner: PlayerView, parent: ViewGroup) = SubtitleView(owner.context).also { layer ->
        layer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        captionStyle.attach(layer)
        parent.addView(layer, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun layers() = listOfNotNull(overlay, embeddedLayer)

    suspend fun select(id: Int?, restore: Long? = null) {
        val candidate = input.providerSubtitle(id)
        if (!input.permitsProviderRestore(restore, candidate?.id)) return
        touched = true
        generation++; job?.cancel(); job = null; pending = null
        if (candidate == null) {
            // Validate and select embedded tracks before clearing a working provider choice.
            tracks.select(PlaybackTrackKind.Subtitle, id)
            clear()
        } else attach(candidate, chosen = true, restore = restore)
    }

    fun autoSelect(values: List<SubtitleCandidate>) {
        if (closed || touched || input.suppressAutomaticProvider || player.currentTracks.isEmpty || player.currentMediaItem == null) return
        val preferences = input.automaticSubtitles.value
        if (preferences.subtitleMode == "foreign") { foreignAudio(values); return }
        if (desired != null || pending != null) return
        val embedded = embeddedText()
        val full = subtitleModeChoice(preferences.subtitleMode, preferences.preferred_audio_language,
            preferences.preferred_subtitle_language, null, embedded)
        if (full != null) { if (!full.key.selected) selectEmbedded(full.key); return }
        if (embedded.any { it.key.selected && !signsOnlySubtitle(it.name, it.forced) }) return
        preferredProviderSubtitle(input, values)?.let(::attach)
    }

    private class EmbeddedText(val group: TrackGroup, val index: Int, val selected: Boolean)

    private fun embeddedText(): List<SubtitleModeTrack<EmbeddedText>> =
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { group ->
            (0 until group.length).filter { group.isTrackSupported(it) }.mapNotNull { index ->
                val format = group.getTrackFormat(index)
                if (format.id?.startsWith(Media3Tracks.PROVIDER_PREFIX) == true) null
                else SubtitleModeTrack(EmbeddedText(group.mediaTrackGroup, index, group.isTrackSelected(index)), format.language,
                    format.selectionFlags and C.SELECTION_FLAG_FORCED != 0, format.label,
                    format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0)
            }
        }

    private fun selectEmbedded(track: EmbeddedText) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(TrackSelectionOverride(track.group, listOf(track.index))).build()
    }

    // "When audio isn't …" is decided again whenever the selected audio language changes, until the viewer picks a subtitle or Off.
    private var decidedAudio: String? = null
    private var decided = false
    private var foreignSatisfied = false

    private fun foreignAudio(values: List<SubtitleCandidate>) {
        val audio = player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }?.let { group ->
            (0 until group.length).firstOrNull(group::isTrackSelected)?.let { group.getTrackFormat(it).language.orEmpty() }
        } ?: return
        if (!decided || audio != decidedAudio) { decided = true; decidedAudio = audio; foreignSatisfied = false; automaticOff() }
        if (foreignSatisfied) return
        val preferences = input.automaticSubtitles.value
        val track = subtitleModeChoice("foreign", preferences.preferred_audio_language, preferences.preferred_subtitle_language, audio, embeddedText())
        if (track != null) {
            foreignSatisfied = true
            selectEmbedded(track.key)
            return
        }
        if (!audioIsForeign(audio, preferences.preferred_audio_language) || desired != null || pending != null) return
        preferredProviderSubtitle(input, values)?.let { foreignSatisfied = true; attach(it) }
    }

    private fun automaticOff() {
        generation++; job?.cancel(); job = null; pending = null
        if (desired != null) clear()
        val parameters = player.trackSelectionParameters
        if (!parameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || parameters.overrides.keys.any { it.type == C.TRACK_TYPE_TEXT })
            player.trackSelectionParameters = parameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    private fun attach(candidate: SubtitleCandidate, chosen: Boolean = false, restore: Long? = null) {
        val operation = ++generation
        pending = candidate.id
        job = scope.launch {
            try {
                val parsed = cache[candidate.id].takeIf { restore == null }
                    ?: withTimeoutOrNull(8_000) { loadSidecar(candidate.id, restore) }
                    ?: error("Subtitle load timed out")
                ensureActive()
                if (closed || generation != operation || !input.permitsProviderRestore(restore, candidate.id) ||
                    input.providerSubtitles.value.none { it.id == candidate.id }) return@launch
                // Only text selection changes: the media item, seek position and audio override do not.
                tracks.select(PlaybackTrackKind.Subtitle, null)
                libassSidecar(parsed.ass)
                timeline = parsed.timeline; desired = candidate.id; shown = null
                rememberSidecar(candidate.id, parsed)
                parsed.canonical?.let { input.rememberProviderContent(candidate.id, it) }
                input.identifyProviderTiming(candidate.id, parsed.digest)
                tracks.providerSelected(desired)
                input.providerCueTiming(candidate.id, parsed.timeline.intervals().takeUnless { signsOnlySubtitle(candidate.label, false) }.orEmpty())
                render()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { if (!closed && generation == operation) failed(error, chosen) }
            finally { if (generation == operation) { pending = null; job = null } }
        }
    }

    private suspend fun loadSidecar(id: String, restore: Long?): Sidecar {
        val bytes = input.loadProviderSubtitle(id, restore)
        return withContext(Dispatchers.Default) {
            Sidecar(parseSidecarCues(bytes, parsers), bytes.takeIf { sidecarMime(it) == MimeTypes.TEXT_SSA },
                MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(), bytes.takeIf { it.size <= GATEWAY_CAPTION_BYTES })
        }
    }

    private fun libassSidecar(bytes: ByteArray?) {
        val libass = libass ?: return
        try { libass.sidecar(bytes) }
        catch (error: Throwable) {
            libass.sidecar(null)
            input.diagnostics?.invoke("subtitle_ass_renderer=media3_fallback subtitle_ass_failure=${error.javaClass.simpleName}")
            return
        }
        if (bytes != null && libass.sidecarActive) input.diagnostics?.invoke("subtitle_ass_renderer=libass subtitle_ass_source=sidecar")
    }

    private fun assRequest(): AssRequest? {
        val renderer = libass ?: return null
        val titleUs = positionMillis().coerceAtLeast(0) * 1000
        val timing = input.subtitleSync.renderTiming(titleUs)
        return renderer.request(
            sidecarTimeMs = { timing.timing.subtitleTimeUs(titleUs) / 1000 },
            embeddedTimeMs = { player.currentPosition - (timing.timing.manualUs ?: 0) / 1000 },
            fontScale = captionStyle.look.scale,
            current = { timing == input.subtitleSync.requests.value },
            applied = { input.subtitleSync.rendered(timing, titleUs) })
    }

    fun clearance(top: Int?) {
        clearanceTop = top
        lift()
    }

    fun look(next: CaptionLook) {
        captionStyle.show(next)
        lift()
    }

    private fun lift() {
        val owner = view?.takeIf { it.height > 0 } ?: return
        owner.getLocationInWindow(ownerAt)
        for (layer in layers() + listOfNotNull(assLayer)) {
            if (layer.height == 0) continue
            layer.getLocationInWindow(layerAt)
            val place = subtitlePlace(owner.width, owner.height, layerAt[0] - ownerAt[0], layerAt[1] - ownerAt[1], layer.width, layer.height,
                clearanceTop, captionStyle.look.lift)
            if (layer is SubtitleView) captionStyle.place(layer, place)
            else if (layer is AssLayer) layer.lift = place.bottom
        }
    }

    fun prefetch(values: List<SubtitleCandidate>) {
        val preferences = input.automaticSubtitles.value
        if (closed || input.suppressAutomaticProvider || preferences.subtitleMode == "never") return
        val preferred = preferences.preferred_subtitle_language ?: return
        for (candidate in values) {
            if (candidate.id in cache || !sameLanguage(candidate.language, preferred)) continue
            scope.launch {
                try {
                    val parsed = loadSidecar(candidate.id, null)
                    if (closed) return@launch
                    rememberSidecar(candidate.id, parsed)
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
            }
        }
    }

    fun sourcesChanged(values: List<SubtitleCandidate>) {
        if (pending?.let { id -> values.none { it.id == id } } == true) {
            generation++; job?.cancel(); job = null; pending = null; foreignSatisfied = false
        }
        if (desired?.let { id -> values.none { it.id == id } } == true) { clear(); foreignSatisfied = false }
        if (!touched && desired == null && pending == null && input.automaticSubtitles.value.subtitleMode == "always")
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        prefetch(values)
        autoSelect(values)
    }

    private fun clear() { libass?.sidecar(null); timeline = null; desired = null; shown = null; input.subtitleSync.select(null); tracks.providerSelected(null); render() }
    private fun render() {
        if (closed) return
        embeddedLayer?.visibility = if (timeline == null) View.VISIBLE else View.INVISIBLE
        val titleUs = positionMillis().coerceAtLeast(0) * 1000
        lift()
        val layer = overlay ?: return
        val drawn = timeline?.takeUnless { libass?.sidecarActive == true }
        if (drawn == null) {
            if (shown?.isEmpty() != true) {
                shown = emptyList()
                captionStyle.show(layer, emptyList())
            }
            return
        }
        var request = input.subtitleSync.renderTiming(titleUs)
        var cues = drawn.cuesAt(request.timing.subtitleTimeUs(titleUs))
        if (cues.isEmpty()) {
            request = input.subtitleSync.renderTiming(titleUs, cueGap = true)
            cues = drawn.cuesAt(request.timing.subtitleTimeUs(titleUs))
        }
        if (cues !== shown) {
            captionStyle.show(layer, cues); shown = cues
            input.diagnostics?.invoke("sidecar_active=true sidecar_cues=${cues.size} sidecar_position_ms=${positionMillis()}")
        }
        input.subtitleSync.rendered(request, titleUs)
    }
    fun close() {
        if (closed) return
        generation++; closed = true; job?.cancel(); ticker.cancel(); timeline = null; player.removeListener(embeddedCues); bind(null); libass?.sidecar(null)
    }
}

@UnstableApi
internal fun parseSidecarCues(bytes: ByteArray, parsers: SubtitleParser.Factory = Media3CleanedSubtitleParsers()): SidecarCueTimeline<Cue> {
    require(bytes.isNotEmpty() && bytes.size <= 8 * 1024 * 1024)
    val parser = parsers.create(Format.Builder().setSampleMimeType(sidecarMime(bytes)).build())
    val groups = mutableListOf<SidecarCueGroup<Cue>>()
    var count = 0L
    parser.parse(bytes, SubtitleParser.OutputOptions.allCues()) { value ->
        check(groups.size < 20_000)
        count += value.cues.size; check(count <= 50_000)
        val start = if (value.startTimeUs == C.TIME_UNSET) 0 else value.startTimeUs.coerceAtLeast(0)
        val end = value.durationUs.takeUnless { it == C.TIME_UNSET }?.let { duration ->
            require(duration >= 0 && duration <= Long.MAX_VALUE - start); start + duration
        }
        groups += SidecarCueGroup(start, end, value.cues)
    }
    require(groups.isNotEmpty()) { "No readable subtitle cues" }
    return SidecarCueTimeline(groups, parser.cueReplacementBehavior == Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE)
}

internal fun sidecarMime(bytes: ByteArray): String {
    val header = bytes.take(512).toByteArray().decodeToString().trimStart('\uFEFF', ' ', '\r', '\n')
    return when { header.startsWith("WEBVTT") -> MimeTypes.TEXT_VTT; header.startsWith("[Script Info]", ignoreCase = true) -> MimeTypes.TEXT_SSA; else -> MimeTypes.APPLICATION_SUBRIP }
}
