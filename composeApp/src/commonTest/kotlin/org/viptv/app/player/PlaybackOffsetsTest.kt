package org.viptv.app.player

import kotlin.test.*

class PlaybackOffsetsTest {
    private fun offsets(initial: TimingOffsets = TimingOffsets(), sync: SubtitleSyncSession = SubtitleSyncSession()) = PlaybackOffsets(initial, sync)

    @Test fun eachPressMovesOneTenthAndClampsAtTenSeconds() {
        val offsets = offsets()
        offsets.shiftAudio(OFFSET_STEP_US)
        offsets.shiftAudio(OFFSET_STEP_US)
        offsets.shiftAudio(OFFSET_STEP_US)
        assertEquals(300_000L, offsets.audioUs)
        repeat(200) { offsets.shiftAudio(OFFSET_STEP_US) }
        assertEquals(OFFSET_LIMIT_US, offsets.audioUs)
        repeat(400) { offsets.shiftSubtitle(-OFFSET_STEP_US) }
        assertEquals(-OFFSET_LIMIT_US, offsets.subtitleUs)
        assertEquals(OFFSET_LIMIT_US, offsets(TimingOffsets(audioUs = 60_000_000)).audioUs)
    }

    @Test fun longProviderAdjustmentsAreIndependentOfAudioAndEmbeddedLimits() {
        val sync = SubtitleSyncSession()
        val offsets = offsets(sync = sync)
        val identity = SubtitleSyncIdentity("release", "audio", "captions")
        sync.select(identity, listOf(SubtitleCueInterval(0, 1_000_000)))
        offsets.shiftSubtitle(120_500_000L)
        assertEquals(120_000_000L, offsets.subtitleUs)
        assertEquals(10_000_000L, sync.subtitleTimeUs(130_000_000L))
        offsets.shiftAudio(120_000_000L)
        assertEquals(10_000_000L, offsets.audioUs)
        sync.undo()
        assertEquals(130_000_000L, sync.subtitleTimeUs(130_000_000L))
        offsets.shiftSubtitle(-120_500_000L)
        assertEquals(120_000_000L, sync.subtitleTimeUs(0))
        sync.select(identity.copy(subtitle = "embedded"), emptyList(), providerTrack = false)
        offsets.shiftSubtitle(120_000_000L)
        assertEquals(10_000_000L, offsets.subtitleUs)
    }

    @Test fun resetsAreIndependent() {
        val offsets = offsets()
        offsets.shiftAudio(500_000)
        offsets.shiftSubtitle(-1_200_000)
        offsets.resetAudio()
        assertEquals(TimingOffsets(0, -1_200_000), TimingOffsets(offsets.audioUs, offsets.subtitleUs))
        offsets.shiftAudio(100_000)
        offsets.resetSubtitle()
        assertEquals(TimingOffsets(100_000, 0), TimingOffsets(offsets.audioUs, offsets.subtitleUs))
    }

    @Test fun labelsAreSignedTenths() {
        assertEquals("+0.3 s", offsetLabel(300_000))
        assertEquals("−1.2 s", offsetLabel(-1_200_000))
        assertEquals("0.0 s", offsetLabel(0))
        assertEquals("+12.0 s", offsetLabel(12_000_000))
        assertEquals("−0.1 s", offsetLabel(-50_000))
        assertEquals("0.0 s", offsetLabel(-49_999))
    }

    @Test fun subtitleTimingDrivesProviderCuesAndARememberedValueAppliesAtOpen() {
        val sync = SubtitleSyncSession()
        val offsets = offsets(TimingOffsets(subtitleUs = 700_000), sync)
        assertEquals(9_300_000L, sync.subtitleTimeUs(10_000_000))
        offsets.shiftSubtitle(-OFFSET_STEP_US)
        assertEquals(9_400_000L, sync.subtitleTimeUs(10_000_000))
        offsets.resetSubtitle()
        assertEquals(10_000_000L, sync.subtitleTimeUs(10_000_000))
    }

    @Test fun audioAcknowledgementIsIndependentAndUndoFencesLateResponses() {
        val offsets = offsets()
        offsets.shiftAudio(500_000)
        val first = offsets.audioRequests.value
        assertTrue(offsets.audioUi.value.applying)
        assertEquals(0L, offsets.audioUi.value.appliedUs)
        offsets.audioRendered(first)
        assertEquals(500_000L, offsets.audioUi.value.appliedUs)
        offsets.shiftAudio(100_000)
        val superseded = offsets.audioRequests.value
        offsets.undoAudio()
        offsets.audioRendered(superseded)
        assertEquals(500_000L, offsets.audioUi.value.appliedUs)
        assertEquals(0L, offsets.subtitleUs)
    }
}
