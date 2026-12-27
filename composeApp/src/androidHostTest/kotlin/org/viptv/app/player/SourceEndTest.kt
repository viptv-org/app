package org.viptv.app.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ConstantBitrateSeekMap
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.viptv.app.downloads.FileEnd

@UnstableApi
class SourceEndTest : SeekingTest() {
    @Test fun aStreamThatStopsLongBeforeItsLengthFailsAtItsLastSound() = streams(film(Index.None, headerMillis = 420_000), startMillis = 110_000) {
        playsUntil { PlayerFact.Failed in facts.snapshot() }
        assertFalse(ended())
        assertTrue(position() in 119_000..121_000, "${position()}")
        assertEquals(PlaybackErrorDetail(SOURCE_CUT), input.failureDetail)
        assertFalse(player.playWhenReady)
        repeat(40) { session.progress() }
        assertEquals(1, facts.snapshot().count { it == PlayerFact.Failed })
        assertTrue(facts.snapshot().none { it is PlayerFact.CutShort })
    }

    @Test fun aWholeStreamWhoseHeaderSaysTooMuchEndsWithItsLastSound() {
        for (film in listOf(film(Index.None, headerMillis = 420_000, sized = true), film(Index.Listed, headerMillis = 420_000, sized = true),
            Mp4File.of(120, indexFirst = true, headerSeconds = 420), film(Index.None, headerMillis = 150_000))) {
            facts.clear()
            streams(film, startMillis = 110_000) {
                playsUntil { ended() || PlayerFact.Failed in facts.snapshot() }
                assertFalse(PlayerFact.Failed in facts.snapshot())
                assertTrue(position() in 118_000..121_000, "${position()}")
            }
        }
    }

    @Test fun aPauseNeitherEndsNorFailsAStream() = streams(film(Index.None, headerMillis = 420_000), startMillis = 110_000) {
        idleUntil { player.bufferedPosition > 0 && !player.isLoading }
        repeat(100) { idleUntil { session.progress(); true } }
        assertFalse(ended() || PlayerFact.Failed in facts.snapshot())
    }

    @Test fun theEndIsTheLastSoundOrPictureWhicheverComesLater() {
        assertEquals(60_000, end(C.TRACK_TYPE_AUDIO to 60, C.TRACK_TYPE_TEXT to 90)?.millis)
        assertEquals(60_000, end(C.TRACK_TYPE_VIDEO to 60)?.millis)
        assertEquals(80_000, end(C.TRACK_TYPE_VIDEO to 80, C.TRACK_TYPE_AUDIO to 60)?.millis)
        assertEquals(80_000, end(C.TRACK_TYPE_VIDEO to 60, C.TRACK_TYPE_AUDIO to 80)?.millis)
    }

    @Test fun aLengthThatIsOnlyEstimatedMakesNoCut() {
        assertEquals(true, end(C.TRACK_TYPE_AUDIO to 60)?.cut)
        assertEquals(false, end(C.TRACK_TYPE_AUDIO to 60, seekMap = ConstantBitrateSeekMap(3_000_000, 0, 128_000, 400))?.cut)
    }

    private fun end(vararg tracks: Pair<Int, Int>, seekMap: SeekMap = SeekMap.Unseekable(180_000_000)): ReachedEnd? {
        val end = object : SourceEnd() {
            override val length = 1_000L
            override fun declaredEnd() = FileEnd.Unknown
            override fun lastPlaceUs(untilUs: Long) = untilUs
        }
        val played = object : Extractor {
            override fun sniff(input: ExtractorInput) = true
            override fun init(output: ExtractorOutput) {
                tracks.forEachIndexed { id, (type, second) -> output.track(id, type).sampleMetadata(second * 1_000_000L, C.BUFFER_FLAG_KEY_FRAME, 1, 0, null) }
                output.seekMap(seekMap)
            }
            override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
            override fun seek(position: Long, timeUs: Long) = Unit
            override fun release() = Unit
        }
        SourceEndExtractor(played, end).apply {
            init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) = Unit
            })
            read(DefaultExtractorInput({ _, _, _ -> C.RESULT_END_OF_INPUT }, 0, 1_000), PositionHolder())
        }
        return end.reached
    }

    private fun streams(content: ByteArray, startMillis: Long, check: Playing.() -> Unit) =
        LocalServer(mapOf("film" to content)).use { server -> plays(server.address("film"), startMillis, check) }

    private fun ended() = PlayerFact.Status("Ended") in facts.snapshot()
    private fun position() = facts.snapshot().filterIsInstance<PlayerFact.Progress>().last().positionMillis
}
