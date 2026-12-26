package org.viptv.app.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.app.features.player.automaticTimingReason
import org.viptv.app.features.player.subtitleTimingStatus
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class GatewaySubtitleTimingTest {
    private val hash = "a".repeat(64)
    private val provider = GatewayCaptionSelection("release", "WEBVTT\n\n00:01.000 --> 00:02.000\nA line\n", "audio:0")
    private val intervals = listOf(SubtitleCueInterval(1_000_000, 2_000_000))
    private fun record(generation: String = "current", revision: Long = 1, audio: String = "audio", subtitle: String = hash,
        state: SubtitleSyncAvailability = SubtitleSyncAvailability.Observing, offset: Long? = null, scale: Double = 1.0) =
        GatewaySubtitleRecord(generation, revision, "media", audio, subtitle, false, state, offset?.let { SubtitleCorrection(0, it, scale) })

    private class Transport(
        private val first: suspend () -> GatewaySubtitleRecord,
        private val polled: suspend () -> GatewaySubtitleRecord,
        private val canonical: String = "WEBVTT\n\n00:01.000 --> 00:02.000\nA line\n",
    ) : GatewaySubtitleTransport {
        val stopped = mutableListOf<String>()
        var attachments = 0
        var starts = 0
        var reads = 0
        override suspend fun attach(id: String): GatewayCaptionAsset {
            attachments++
            return GatewayCaptionAsset(canonical, "a".repeat(64))
        }
        override suspend fun start(id: String): GatewaySubtitleRecord { starts++; return first() }
        override suspend fun read(): GatewaySubtitleRecord { reads++; return polled() }
        override suspend fun stop(generation: String) { stopped += generation }
    }

    private fun session() = SubtitleSyncSession().apply {
        select(SubtitleSyncIdentity("viewer", "audio:0", "release"), intervals)
        configureRoute(SubtitleSyncRoute.BrowserGatewayHls)
    }

    @Test fun existingGatewayLeaseIsUsedOnlyAfterOptInAndRemainsPendingUntilRendered() = runTest {
        val session = session()
        val transport = Transport({ record() }, { record(revision = 2, state = SubtitleSyncAvailability.Accepted, offset = 400_000) })
        val observer = GatewaySubtitleTiming(backgroundScope, session, transport)
        observer.select(provider)
        runCurrent()
        assertEquals(0, transport.attachments)
        assertEquals(0, transport.starts)
        assertFalse(session.ui.value.automatic)
        session.resumeAutomatic()
        runCurrent()
        assertEquals(1, transport.attachments)
        assertEquals(1, transport.starts)
        advanceTimeBy(2_100); runCurrent()
        val pending = session.renderTiming(3_000_000, cueGap = true)
        assertTrue(session.ui.value.applying)
        assertEquals(0L, session.ui.value.appliedUs)
        session.rendered(pending, 3_000_000)
        assertEquals(400_000L, session.ui.value.appliedUs)
        assertEquals(listOf("current"), transport.stopped)
    }

    @Test fun offFencesAStartStillAwaitingItsGenerationAndRevokesOnlyThatRecord() = runTest {
        val session = session()
        val delayed = CompletableDeferred<GatewaySubtitleRecord>()
        val transport = Transport({ delayed.await() }, { error("must not poll after off") })
        val observer = GatewaySubtitleTiming(backgroundScope, session, transport)
        observer.select(provider)
        session.resumeAutomatic(); runCurrent()
        assertEquals(1, transport.starts)
        observer.select(null)
        session.selectTrack(null, providerTrack = false)
        delayed.complete(record(state = SubtitleSyncAvailability.Accepted, offset = 400_000)); runCurrent()
        assertEquals(listOf("current"), transport.stopped)
        assertEquals(0L, session.ui.value.appliedUs)
        assertEquals(0, transport.reads)
    }

    @Test fun aRecordForDifferentAudioOrGenerationCannotMoveTheCue() = runTest {
        val session = session()
        val transport = Transport({ record() }, { record(generation = "wrong", audio = "other", revision = 50,
            state = SubtitleSyncAvailability.Accepted, offset = 400_000) })
        val observer = GatewaySubtitleTiming(backgroundScope, session, transport)
        observer.select(provider)
        session.resumeAutomatic(); runCurrent(); advanceTimeBy(2_100); runCurrent()
        assertEquals(3_000_000L, session.subtitleTimeUs(3_000_000L, true))
        assertEquals(listOf("current"), transport.stopped)
        assertEquals(SubtitleSyncAvailability.Failed, session.availability)
    }

    @Test fun ineligibleCaptionsDoNotOfferAutomaticTimingForSignsOrAnUnconfirmedDub() {
        val audio = GatewaySubtitleAudio(0, "en")
        val track = PlaybackTrack(0, "English", true, "en")
        assertTrue(audio.matches(listOf(track)))
        assertFalse(audio.matches(listOf(track.copy(language = "ja"))))
        assertFalse(audio.matches(listOf(track, PlaybackTrack(1, "Japanese", false, "ja"))))
        assertFalse(gatewayCaptionEligible("Signs & Songs", forced = false, cueText = listOf("OPENING SONG")))
        assertFalse(gatewayCaptionEligible("English", forced = true, cueText = listOf("Dialogue")))
        assertFalse(gatewayCaptionEligible("Full Subtitles (English Dub)", forced = false, cueText = listOf("Dialogue"), audioLanguage = "jpn"))
        assertFalse(gatewayCaptionEligible("Full Subtitles (Dub: English)", forced = false, cueText = listOf("Dialogue"), audioLanguage = "jpn"))
        assertFalse(gatewayCaptionEligible("Full Subtitles (Dub: eng)", forced = false, cueText = listOf("Dialogue")))
        assertTrue(gatewayCaptionEligible("Full Subtitles (JPN Dub)", forced = false, cueText = listOf("Dialogue"), audioLanguage = "ja"))
        assertFalse(gatewayCaptionEligible("Full Subtitles", forced = false, cueText = listOf("♫ Song ♫", "[Door opens]")))
        assertFalse(gatewayCaptionEligible("Full Subtitles", forced = false, cueText = emptyList()))
        assertTrue(gatewayCaptionEligible("English Full Subtitles", forced = false, cueText = listOf("Dialogue"), audioLanguage = "ja"))
    }

    @Test fun changedCanonicalAssetCannotStartAnalysis() = runTest {
        val session = session()
        val transport = Transport({ error("cannot start") }, { error("cannot read") }, canonical = "another release")
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        runCurrent()
        assertEquals(1, transport.attachments)
        assertEquals(0, transport.starts)
        assertEquals(SubtitleSyncAvailability.Failed, session.availability)
    }

    @Test fun aTimedOutPollStopsTheKnownRecordAndKeepsManualTimingAvailable() = runTest {
        val session = session()
        val transport = Transport({ record() }, { delay(120_000); error("too late") })
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        advanceTimeBy(65_100)
        runCurrent()
        assertEquals(SubtitleSyncAvailability.Failed, session.availability)
        assertEquals(listOf("current"), transport.stopped)
        session.adjustManual(100_000)
        val request = session.renderTiming(2_000_000)
        assertEquals(0L, session.ui.value.appliedUs)
        session.rendered(request, 2_000_000)
        assertEquals(100_000L, session.ui.value.appliedUs)
    }

    @Test fun affineEvidenceCannotBecomeAnUnqualifiedFixedDelay() = runTest {
        val session = session()
        val transport = Transport({ record(state = SubtitleSyncAvailability.Accepted, offset = 400_000, scale = 1.001) },
            { error("accepted response is terminal") })
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        runCurrent()
        assertEquals(SubtitleSyncAvailability.Ambiguous, session.availability)
        assertEquals(3_000_000L, session.subtitleTimeUs(3_000_000L, true))
        assertEquals(listOf("current"), transport.stopped)
    }

    @Test fun aManualGestureRevokesAnalysisAndWinsOverLateEvidence() = runTest {
        val session = session()
        val delayed = CompletableDeferred<GatewaySubtitleRecord>()
        val transport = Transport({ record() }, { delayed.await() })
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        advanceTimeBy(2_100)
        assertEquals(1, transport.reads)
        session.adjustManual(-100_000)
        delayed.complete(record(revision = 2, state = SubtitleSyncAvailability.Accepted, offset = 400_000))
        runCurrent()
        val request = session.renderTiming(2_000_000, cueGap = true)
        session.rendered(request, 2_000_000)
        assertEquals(-100_000L, session.ui.value.appliedUs)
        assertEquals(listOf("current"), transport.stopped)
    }


    @Test fun aLostStartResponseRevokesOnlyTheAttachedAssetIfTheWorkerWasCreated() = runTest {
        val session = session()
        val transport = Transport({ delay(120_000); error("too late") }, { record() })
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        advanceTimeBy(12_100)
        runCurrent()
        assertEquals(SubtitleSyncAvailability.Failed, session.availability)
        assertEquals(listOf("current"), transport.stopped)
    }

    @Test fun aRevokedLeaseCannotRetimePreviouslyVisibleSubtitles() = runTest {
        val session = session()
        val transport = Transport({ record() }, { error("expired playback") })
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        advanceTimeBy(2_100)
        runCurrent()
        assertEquals(SubtitleSyncAvailability.Failed, session.availability)
        assertEquals(3_000_000L, session.subtitleTimeUs(3_000_000L, true))
        assertEquals(listOf("current"), transport.stopped)
    }


    @Test fun retainedAudioUnavailabilityHasItsOwnHelpAndPreservesManualAdjustment() = runTest {
        val session = session()
        val transport = Transport({ record(state = SubtitleSyncAvailability.RetainedAudioUnavailable) }, { error("terminal response") })
        val timing = GatewaySubtitleTiming(backgroundScope, session, transport)
        timing.select(provider)
        session.resumeAutomatic()
        runCurrent()
        assertEquals("Automatic timing unavailable", subtitleTimingStatus(session.ui.value))
        assertEquals("Can’t check timing with this audio. Adjust it manually.", automaticTimingReason(session.ui.value))
        assertEquals(listOf("current"), transport.stopped)
        session.adjustManual(100_000)
        val request = session.renderTiming(2_000_000)
        session.rendered(request, 2_000_000)
        assertEquals(100_000L, session.ui.value.appliedUs)
    }

}
