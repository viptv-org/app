package org.viptv.app.player

import kotlin.math.roundToLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class SubtitleSyncIdentity(val media: String, val audio: String, val subtitle: String)

internal data class SubtitleCueInterval(val startUs: Long, val endUs: Long)

internal data class SubtitleAnalysisTarget(val epoch: Long, val cues: List<SubtitleCueInterval>)

internal data class SubtitleCorrection(val anchorUs: Long, val offsetUs: Long, val scale: Double = 1.0) {
    init {
        require(scale.isFinite() && scale in .995..1.005)
        require(offsetUs in -30_000_000..30_000_000)
        require(anchorUs >= 0)
    }

    fun subtitleTimeUs(titleTimeUs: Long, manualDelayUs: Long = 0): Long =
        (anchorUs + (titleTimeUs.toDouble() - anchorUs - offsetUs - manualDelayUs) / scale).roundToLong()
}

internal enum class SubtitleSyncAvailability { Unavailable, Observing, Accepted, Ambiguous, RetainedAudioUnavailable, Failed }

internal enum class SubtitleSyncRoute(val qualified: Boolean, val driftQualified: Boolean = false) {
    AndroidPhonePcm(false), AndroidTelevisionPcm(false), BrowserGatewayHls(false),
}

internal data class SubtitleTiming(val correction: SubtitleCorrection? = null, val manualUs: Long? = null) {
    fun subtitleTimeUs(titleTimeUs: Long): Long = correction?.subtitleTimeUs(titleTimeUs, manualUs ?: 0)
        ?: (titleTimeUs - (manualUs ?: 0))
    fun effectiveUs(titleTimeUs: Long): Long = titleTimeUs - subtitleTimeUs(titleTimeUs)
}

internal data class ConfirmedSubtitleDelay(val delayUs: Long, val autoOptedIn: Boolean)

internal data class RendererTimingRequest<T>(val revision: Long, val timing: T)

internal data class SubtitleSyncUiState(
    val providerSelected: Boolean = false,
    val localAudioAvailable: Boolean = false,
    val automatic: Boolean = false,
    val manual: Boolean = false,
    val manualDelayUs: Long = 0,
    val availability: SubtitleSyncAvailability = SubtitleSyncAvailability.Unavailable,
    val corrected: Boolean = false,
    val appliedUs: Long = 0,
    val applying: Boolean = false,
    val failed: Boolean = false,
    val canUndo: Boolean = false,
    val experimental: Boolean = false,
    val trackCanBeAnalysed: Boolean = false,
    val qualified: Boolean = false,
    val scopeRevision: Long = 0,
    val trackSelected: Boolean = false,
)

internal class SubtitleSyncSession {
    var epoch = 0L
        private set
    var revision = -1L
        private set
    var observationRevision = -1L
        private set
    var availability = SubtitleSyncAvailability.Unavailable
        private set
    private var identity: SubtitleSyncIdentity? = null
    private var scopeRevision = 0L
    private var cues: List<SubtitleCueInterval> = emptyList()
    private var provider = false
    private var route: SubtitleSyncRoute? = null
    private var preference: Boolean? = null
    private var autoOptIn = false
    private var localAudioAvailable = false
    private var lastTitleUs = 0L
    private var candidate: SubtitleCorrection? = null
    private var candidateAtUs = 0L
    private var timingRevision = 0L
    private var applied = SubtitleTiming()
    private var confirmedRevision = -1L
    private data class Gesture(val timing: SubtitleTiming, val auto: Boolean)
    private var undo: Gesture? = null
    private var previousUndo: Gesture? = null
    private var failed: Gesture? = null
    private var currentGesture = false
    private var pendingPersistence = false
    private val remembered = LinkedHashMap<SubtitleSyncIdentity, Long>()
    internal var readManual: (SubtitleSyncIdentity) -> Long? = { null }
    internal var writeManual: (SubtitleSyncIdentity, Long?) -> Unit = { _, _ -> }
    private val mutableRequest = MutableStateFlow(RendererTimingRequest(0L, applied))
    val requests = mutableRequest.asStateFlow()
    private val wanted get() = mutableRequest.value.timing
    val manual get() = wanted.manualUs != null
    private val automatic get() = autoOptIn || (route?.qualified == true && preference != false)
    private val trackEligible get() = provider && cues.size in 1..16_384
    private val canAnalyse get() = trackEligible && localAudioAvailable
    private val mutableUi = MutableStateFlow(SubtitleSyncUiState())
    val ui = mutableUi.asStateFlow()
    private val mutableTarget = MutableStateFlow<SubtitleAnalysisTarget?>(null)
    val target = mutableTarget.asStateFlow()

    fun select(value: SubtitleSyncIdentity?, intervals: List<SubtitleCueInterval> = cues, providerTrack: Boolean = true) {
        if (identity == value && intervals === cues && provider == providerTrack) return
        require(intervals.size <= 20_000 && intervals.all { it.startUs >= 0 && it.endUs > it.startUs })
        val changed = identity != value
        identity = value
        provider = value != null && providerTrack
        cues = if (provider) intervals else emptyList()
        if (changed) {
            scopeRevision++
            val saved = value?.let { remembered[it] ?: readManual(it) }?.let(::clampManual)
            failed = null
            undo = null
            previousUndo = null
            currentGesture = false
            pendingPersistence = false
            applied = SubtitleTiming()
            request(SubtitleTiming(manualUs = saved), force = true)
        }
        restart()
    }

    fun selectTrack(value: SubtitleSyncIdentity?, providerTrack: Boolean) {
        if (identity != value || provider != providerTrack) {
            val sameProvider = provider && providerTrack && identity?.media == value?.media && identity?.subtitle == value?.subtitle
            select(value, if (sameProvider) cues else emptyList(), providerTrack)
        }
    }

    fun audioChanged(audio: String) { identity?.let { select(it.copy(audio = audio), cues, provider) } }

    fun configureRoute(value: SubtitleSyncRoute) { route = value; restart() }

    fun setLocalAudioAvailable(value: Boolean) {
        if (localAudioAvailable == value) return
        localAudioAvailable = value
        restart()
    }

    fun setPreference(value: Boolean?) {
        if (preference == value && (value != false || !autoOptIn)) return
        preference = value
        if (value == false) {
            autoOptIn = false
            undo = null
            failed = null
            request(SubtitleTiming(manualUs = wanted.manualUs))
        }
        restart()
    }

    fun setAutomatic(value: Boolean) {
        if (value) resumeAutomatic() else setPreference(false)
    }

    fun resumeAutomatic() {
        if (!canAnalyse) return
        gesture()
        autoOptIn = true
        request(SubtitleTiming(), persist = true)
        restart()
    }

    fun resetTiming() {
        gesture()
        request(SubtitleTiming(), persist = true)
        restart()
    }

    fun undo() {
        val before = undo ?: return
        undo = null
        failed = null
        currentGesture = false
        autoOptIn = before.auto
        request(before.timing, persist = true)
        restart()
    }

    fun retry() {
        val retry = failed ?: return
        gesture()
        autoOptIn = retry.auto
        request(retry.timing, persist = true, force = true)
        restart()
    }

    private fun gesture() {
        previousUndo = undo
        undo = Gesture(wanted, autoOptIn)
        currentGesture = true
        failed = null
    }

    fun audioTimingChanged() = discontinuity()

    fun discontinuity() {
        request(wanted.copy(correction = applied.correction), force = true)
        restart()
    }

    fun analysisFailed(operation: Long, retainedAudioUnavailable: Boolean = false) {
        if (operation != epoch || manual) return
        candidate = null
        if (wanted.correction != applied.correction) request(wanted.copy(correction = applied.correction))
        availability = if (retainedAudioUnavailable) SubtitleSyncAvailability.RetainedAudioUnavailable else SubtitleSyncAvailability.Failed
        publish()
    }

    private fun restart() {
        epoch++
        revision = -1
        observationRevision = -1
        candidate = null
        availability = if (automatic && !manual && canAnalyse) SubtitleSyncAvailability.Observing else SubtitleSyncAvailability.Unavailable
        publish()
    }

    fun offer(epoch: Long, revision: Long, state: SubtitleSyncAvailability, value: SubtitleCorrection? = null,
        observationRevision: Long = revision): Boolean {
        if (!automatic || !canAnalyse || this.epoch != epoch || observationRevision <= this.observationRevision || revision < this.revision || manual) return false
        if (state == SubtitleSyncAvailability.Accepted && value == null) return false
        val correction = value?.takeIf { it.scale == 1.0 || route?.driftQualified == true }
        if (state == SubtitleSyncAvailability.Accepted && correction == null) return false
        if (state == SubtitleSyncAvailability.Accepted && revision == this.revision && correction != (candidate ?: wanted.correction)) return false
        this.revision = revision
        this.observationRevision = observationRevision
        availability = state
        if (state == SubtitleSyncAvailability.Accepted && correction != wanted.correction) { candidate = correction; candidateAtUs = lastTitleUs }
        publish()
        return true
    }

    fun confirmedManualDelay(): ConfirmedSubtitleDelay? = applied.manualUs?.let { ConfirmedSubtitleDelay(it, autoOptIn) }

    fun restoreConfirmedManualDelay(delay: ConfirmedSubtitleDelay) {
        autoOptIn = delay.autoOptedIn
        request(SubtitleTiming(manualUs = clampManual(delay.delayUs)))
        restart()
    }

    fun manualDelay(delayUs: Long, newGesture: Boolean = true) {
        if (newGesture) gesture()
        request(SubtitleTiming(applied.correction, clampManual(delayUs)), persist = true)
        restart()
    }

    private fun clampManual(value: Long) = if (provider) clampProviderSubtitleOffset(value) else clampOffset(value)

    fun adjustManual(deltaUs: Long, newGesture: Boolean = true) = manualDelay((wanted.manualUs ?: 0) + deltaUs, newGesture)

    fun subtitleTimeUs(titleTimeUs: Long, cueGap: Boolean = false): Long {
        val request = renderTiming(titleTimeUs, cueGap)
        rendered(request, titleTimeUs)
        return request.timing.subtitleTimeUs(titleTimeUs)
    }

    fun renderTiming(titleTimeUs: Long, cueGap: Boolean = false): RendererTimingRequest<SubtitleTiming> {
        lastTitleUs = titleTimeUs
        if (!manual && automatic && (cueGap || titleTimeUs - candidateAtUs >= 5_000_000)) candidate?.let {
            candidate = null
            request(SubtitleTiming(correction = it))
        }
        return requests.value
    }

    fun rendered(request: RendererTimingRequest<SubtitleTiming>, titleTimeUs: Long) {
        if (request != requests.value || request.revision < confirmedRevision) return
        lastTitleUs = titleTimeUs
        if (request.revision != confirmedRevision) {
            confirmedRevision = request.revision
            applied = request.timing
            if (pendingPersistence) rememberManual(applied.manualUs)
            pendingPersistence = false
        }
        publish()
    }

    fun refused(request: RendererTimingRequest<SubtitleTiming>) {
        if (request != requests.value || request.revision <= confirmedRevision || wanted == applied) return
        failed = Gesture(wanted, autoOptIn)
        if (currentGesture) {
            autoOptIn = undo?.auto ?: false
            undo = previousUndo
        }
        currentGesture = false
        pendingPersistence = false
        request(applied, force = true)
        restart()
    }

    private fun rememberManual(delayUs: Long?) {
        val selected = identity ?: return
        remembered.remove(selected)
        if (delayUs != null) {
            remembered[selected] = delayUs
            if (remembered.size > 64) remembered.remove(remembered.keys.first())
        }
        writeManual(selected, delayUs)
    }

    private fun request(timing: SubtitleTiming, persist: Boolean = false, force: Boolean = false) {
        pendingPersistence = pendingPersistence || persist
        if (wanted == timing && !force) {
            if (persist && confirmedRevision == requests.value.revision) {
                rememberManual(timing.manualUs)
                pendingPersistence = false
            }
        } else mutableRequest.value = RendererTimingRequest(++timingRevision, timing)
        publish()
    }

    private fun publish() {
        mutableUi.value = SubtitleSyncUiState(provider, localAudioAvailable, automatic, applied.manualUs != null,
            applied.manualUs ?: 0, availability, applied.correction != null, applied.effectiveUs(lastTitleUs),
            wanted != applied, failed != null, undo != null, automatic && route?.qualified != true, trackEligible, route?.qualified == true, scopeRevision, identity != null)
        mutableTarget.value = if (automatic && !manual && canAnalyse &&
            availability != SubtitleSyncAvailability.Failed && availability != SubtitleSyncAvailability.RetainedAudioUnavailable)
            SubtitleAnalysisTarget(epoch, cues) else null
    }
}
