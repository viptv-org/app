package org.viptv.app

import org.viptv.app.player.*
import kotlin.test.*

class PlaybackTimelineTest {
    @Test fun gatewayCutPreservesOriginalHistoryClockAndFullDuration() {
        val input = PlaybackInput("lease", "https://media.example/clip", timelineOffsetMillis = 48_600, durationMillis = 1_855_968)
        val progress = input.mediaProgress(12_300, 30_000)
        assertEquals(60_900L, progress.positionMillis)
        assertEquals(1_855_968L, progress.durationMillis)
        assertEquals(48_600L, input.mediaProgress(-10, null).positionMillis)
    }
    @Test fun standaloneAndDirectPlaybackKeepTheirOwnClock() {
        val input = PlaybackInput("local", "file:///movie")
        assertEquals(PlayerFact.Progress(12_300, 30_000), input.mediaProgress(12_300, 30_000))
        assertNull(input.mediaProgress(0, null).durationMillis)
    }
    @Test fun rollingHlsWindowPreservesFortyMinutePositionAndTrackingClock() {
        val input = PlaybackInput("lease", "https://media.example/index.m3u8", durationMillis = 2_700_000)
        assertEquals(PlayerFact.Progress(2_400_000, 2_700_000),
            input.mediaProgress(720_000, 720_000, windowOffsetMillis = 1_680_000))
        assertEquals(PlayerFact.Progress(2_400_000, 2_700_000),
            input.mediaProgress(714_000, 720_000, windowOffsetMillis = 1_686_000))
    }
    @Test fun rollingWindowAndGatewaySeekHaveIndependentOrigins() {
        val input = PlaybackInput("lease", "https://media.example/index.m3u8", timelineOffsetMillis = 600_000, durationMillis = 2_700_000)
        assertEquals(PlayerFact.Progress(2_400_000, 2_700_000),
            input.mediaProgress(720_000, 720_000, windowOffsetMillis = 1_080_000))
        assertEquals(720_000L, input.mediaSeekPosition(2_400_000, windowOffsetMillis = 1_080_000))
        assertEquals(0L, input.mediaSeekPosition(1_000, windowOffsetMillis = 1_080_000))
    }
    @Test fun aPictureFromAPartThePlaylistHasDroppedKeepsItsPlace() {
        val input = PlaybackInput("lease", "https://media.example/index.m3u8", timelineOffsetMillis = 600_000, durationMillis = 2_700_000)
        assertEquals(PlayerFact.Progress(642_700, 2_700_000), input.mediaProgress(-37_300, 60_000, windowOffsetMillis = 80_000))
        assertEquals(600_000L, input.mediaProgress(-80_010, 60_000, windowOffsetMillis = 80_000).positionMillis)
        assertEquals(0L, PlaybackInput("channel", "https://media.example/index.m3u8", live = true).mediaProgress(-37_300, null).positionMillis)
    }
    @Test fun aLengthThePositionHasLeftBehindIsUnknown() {
        val input = PlaybackInput("direct", "https://media.example/film.mkv")
        assertEquals(PlayerFact.Progress(2_430_000, 2_400_000), input.mediaProgress(2_430_000, 2_400_000))
        assertEquals(PlayerFact.Progress(2_430_001, null), input.mediaProgress(2_430_001, 2_400_000))
    }
    @Test fun aFileThatIsLongerThanListedCountsWithItsOwnLength() {
        val input = PlaybackInput("download", "file:///film.mkv", durationMillis = 2_400_000)
        assertEquals(PlayerFact.Progress(60_000, 6_000_000), input.mediaProgress(60_000, 6_000_000))
        assertEquals(PlayerFact.Progress(60_000, 2_400_000), input.mediaProgress(60_000, 2_405_000))
        assertEquals(PlayerFact.Progress(60_000, 2_405_001), input.mediaProgress(60_000, 2_405_001))
        assertEquals(PlayerFact.Progress(60_000, 2_400_000), input.mediaProgress(60_000, 1_800_000))
        assertEquals(PlayerFact.Progress(3_000_000, null), input.mediaProgress(3_000_000, 2_400_000))
    }
    @Test fun aPlaylistOnlyKnowsWhatIsReady() {
        val input = PlaybackInput("lease", "https://media.example/index.m3u8", timelineOffsetMillis = 600_000, durationMillis = 2_400_000)
        assertEquals(PlayerFact.Progress(2_430_000, 2_400_000), input.mediaProgress(1_830_000, 1_920_000))
        assertEquals(PlayerFact.Progress(3_000_000, null), input.mediaProgress(2_400_000, 2_500_000))
    }
    @Test fun aKnownLengthFillsInUntilThePositionHasLeftItBehind() {
        assertEquals(2_400_000L, PlayerFact.Progress(2_430_000, null).durationOr(2_400_000, null))
        assertNull(PlayerFact.Progress(2_430_001, null).durationOr(2_400_000, null))
        assertEquals(6_000_000L, PlayerFact.Progress(3_000_000, 6_000_000).durationOr(2_400_000, null))
    }
    @Test fun aSkipForwardNeverLandsBeforeThePosition() {
        assertEquals(70_000, seekLanding(70_000, positionMillis = 60_000, lengthMillis = 300_000))
        assertEquals(300_000, seekLanding(305_000, positionMillis = 295_000, lengthMillis = 300_000))
        assertEquals(310_000, seekLanding(320_000, positionMillis = 310_000, lengthMillis = 300_000))
        assertEquals(300_000, seekLanding(300_000, positionMillis = 310_000, lengthMillis = 300_000))
        assertEquals(0, seekLanding(-5_000, positionMillis = 5_000, lengthMillis = 300_000))
        for (unknown in listOf(null, 0L)) assertEquals(320_000, seekLanding(320_000, positionMillis = 310_000, lengthMillis = unknown))
    }
    @Test fun theEndOfTheBarIsNeverBeforeThePosition() {
        assertEquals(300_000, placeOnTheBar(1f, positionMillis = 60_000, lengthMillis = 300_000))
        assertEquals(310_000, placeOnTheBar(1f, positionMillis = 310_000, lengthMillis = 300_000))
        assertEquals(150_000, placeOnTheBar(.5f, positionMillis = 310_000, lengthMillis = 300_000))
        assertEquals(0, placeOnTheBar(-1f, positionMillis = 310_000, lengthMillis = 300_000))
    }
}
