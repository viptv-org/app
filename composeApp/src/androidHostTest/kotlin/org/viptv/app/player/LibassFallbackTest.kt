package org.viptv.app.player

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SubtitleParser
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.type.AssRenderType
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.viptv.app.RecordedList
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertNull
import kotlin.test.assertTrue

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LibassFallbackTest {
    @get:Rule val folder = TemporaryFolder()

    @After fun forgetCodecs() = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.clearDecoderInfoCache()

    private class RecordedEvents(private val throwing: Boolean = false) : LibassEvents {
        val formats = RecordedList<Format>()
        val events = RecordedList<Triple<String, Long, String>>()
        val errors = RecordedList<Throwable>()
        override val failed get() = errors.isNotEmpty()
        override fun fail(error: Throwable) { errors += error }
        override fun track(format: Format) { formats += format }
        override fun event(trackId: String, startMs: Long, durationMs: Long, data: ByteArray, offset: Int, length: Int) {
            if (throwing) throw UnsatisfiedLinkError("libass")
            events += Triple(trackId, startMs, data.decodeToString(offset, offset + length))
        }
    }

    private fun idleUntil(state: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Media3 never reached the expected state ${state()}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(10)
        }
    }

    private fun player(extractors: ExtractorsFactory, parsers: SubtitleParser.Factory): ExoPlayer {
        val context = RuntimeEnvironment.getApplication()
        return ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context), extractors)
            .setSubtitleParserFactory(parsers)).build()
    }

    private fun anime() = folder.newFile("anime.mkv").apply {
        writeBytes(requireNotNull(LibassFallbackTest::class.java.getResourceAsStream("/subtitles/anime-signs-full.mkv")).readBytes())
    }

    @Test fun matroskaEventsReachLibassWithTheirTimesAndBlocks() {
        val events = RecordedEvents()
        val pictures = ListedPictures()
        val cleaned = Media3CleanedSubtitleParsers()
        val player = player(libassExtractors(DefaultExtractorsFactory().setSubtitleParserFactory(cleaned), cleaned,
            AssHandler(AssRenderType.OVERLAY_CANVAS), events, picture = pictures::found), cleaned)
        try {
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(anime())))
            player.prepare()
            idleUntil { events.events.any { it.third.endsWith("We're late again, aren't we?") } }
            assertTrue(pictures.any)
            assertEquals(2, events.formats.size)
            assertTrue(events.formats.all { it.codecs == MimeTypes.TEXT_SSA || it.sampleMimeType == MimeTypes.TEXT_SSA })
            assertTrue(events.events.any { it.third == "0,0,Sign,,0,0,0,,{\\pos(480,300)}Ramen Shop" })
            assertTrue(events.events.all { it.first in events.formats.map(Format::id) && it.second >= 0 })
            val placement = AssPlacement(events.formats.first().initializationData[1].decodeToString(),
                "ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text")
            val lifted = events.events.map { it.third }.distinct().filter(placement::lifts)
            assertEquals(listOf("2,0,Default,,0,0,0,,Are you coming or not?", "4,0,Default,,0,0,0,,We're late again, aren't we?"), lifted)
            assertNull(events.errors.firstOrNull())
            idleUntil { !player.currentTracks.isEmpty }
            val exposed = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.map { it.getTrackFormat(0).id?.substringAfter(':') }
            assertEquals(events.formats.map(Format::id).sortedBy { it }, exposed.sortedBy { it })
        } finally { player.release() }
    }

    @Test fun aLibassFailureWhileReadingEventsKeepsPlaybackGoing() {
        val events = RecordedEvents(throwing = true)
        val cleaned = Media3CleanedSubtitleParsers()
        val player = player(libassExtractors(DefaultExtractorsFactory().setSubtitleParserFactory(cleaned), cleaned,
            AssHandler(AssRenderType.OVERLAY_CANVAS), events), cleaned)
        try {
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(anime())))
            player.prepare()
            idleUntil { player.playbackState == Player.STATE_READY && !player.isLoading }
            assertNull(player.playerError)
            assertTrue(events.errors.single() is LinkageError, "${events.errors}")
        } finally { player.release() }
    }

    @Test fun whenLibassCannotLoadTheEmbeddedTrackPlaysWithTheCleanedParser() {
        val diagnostics = RecordedList<String>()
        val cleaned = Media3CleanedSubtitleParsers()
        val stats = PlaybackStats()
        val libass = Media3Libass(cleaned, { diagnostics += it }, stats)
        val player = player(libass.extractors(DefaultExtractorsFactory().setSubtitleParserFactory(libass.parsers)), libass.parsers)
        val cues = RecordedList<String>()
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) { cueGroup.cues.mapNotNullTo(cues) { it.text?.toString() } }
        })
        libass.attach(player)
        try {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredTextLanguage("en")
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(anime())))
            player.prepare()
            player.play()
            idleUntil({ "position=${player.currentPosition} cues=$cues diagnostics=$diagnostics" }) {
                player.playbackState == Player.STATE_ENDED || player.playerError != null }
            assertNull(player.playerError)
            assertEquals(listOf("Ramen Shop", "Running toward the morning light", "Class 2-B"), cues.distinct())
            assertTrue(libass.failed)
            assertTrue(diagnostics.any { it.startsWith("subtitle_ass_renderer=media3_fallback subtitle_ass_failure=") }, diagnostics.toString())
            assertNull(libass.request({ 0 }, { 0 }, 1f))
            val heartbeat = assertNotNull(stats.drain())
            assertEquals("media3_fallback", heartbeat.getValue("subtitle_renderer").jsonPrimitive.content)
            assertTrue(heartbeat.getValue("subtitle_failure").jsonPrimitive.content in MISSING_LIBRARY, "$heartbeat")
        } finally { libass.close(); player.release() }
    }

    @Test fun aParserThatFailsHandsItsSamplesToTheCleanedParser() {
        val events = RecordedEvents()
        val cleaned = Media3CleanedSubtitleParsers()
        val failing = object : SubtitleParser.Factory by cleaned {
            override fun create(format: Format): SubtitleParser = object : SubtitleParser by cleaned.create(format) {
                override fun parse(data: ByteArray, offset: Int, length: Int, outputOptions: SubtitleParser.OutputOptions,
                    output: androidx.media3.common.util.Consumer<CuesWithTiming>) { throw IllegalStateException("render") }
            }
        }
        val header = requireNotNull(javaClass.getResourceAsStream("/subtitles/anime-hidden-warning.ass")).readBytes().decodeToString()
            .substringBefore("[Events]")
        val format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_SSA).setInitializationData(listOf(
            "Format: Start, End, ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text".encodeToByteArray(),
            header.encodeToByteArray())).build()
        val parser = LibassParsers(failing, cleaned, events).create(format)
        val sample = "Dialogue: 0:00:00:00,0:00:02:00,4,0,Default,,0,0,0,,Spoken line".encodeToByteArray()
        val parsed = mutableListOf<CuesWithTiming>()
        parser.parse(sample, 0, sample.size, SubtitleParser.OutputOptions.allCues()) { parsed += it }
        assertTrue(events.failed)
        assertEquals("Spoken line", parsed.flatMap { it.cues }.single().text.toString())
    }

    @Test fun aSampleAfterTheFailureStillReachesTheTrack() {
        val events = RecordedEvents(throwing = true)
        val delivered = RecordedList<Long>()
        val sink = object : TrackOutput {
            override fun format(format: Format) = Unit
            override fun sampleData(input: androidx.media3.common.DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = length
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { delivered += timeUs }
        }
        val bytes = "Dialogue: 0:00:00:00,0:00:02:50,4,0,Default,,0,0,0,,Spoken line".encodeToByteArray()
        val output = LibassTrackOutput(sink, events) { ParsableByteArray(bytes) }
        output.format(Format.Builder().setId("3").setSampleMimeType(MimeTypes.TEXT_SSA).build())
        output.sampleMetadata(1_000_000, C.BUFFER_FLAG_KEY_FRAME, bytes.size, 0, null)
        output.sampleMetadata(4_000_000, C.BUFFER_FLAG_KEY_FRAME, bytes.size, 0, null)
        assertEquals(listOf(1_000_000L, 4_000_000L), delivered)
        assertEquals(1, events.errors.size)
    }

    @Test fun matroskaTimecodesBecomeTheEventStartAndDuration() {
        val events = RecordedEvents()
        var duration = -1L
        val recording = object : LibassEvents by events {
            override fun event(trackId: String, startMs: Long, durationMs: Long, data: ByteArray, offset: Int, length: Int) {
                duration = durationMs; events.event(trackId, startMs, durationMs, data, offset, length)
            }
        }
        val sink = object : TrackOutput {
            override fun format(format: Format) = Unit
            override fun sampleData(input: androidx.media3.common.DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = length
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
        }
        val bytes = "Dialogue: 0:00:00:00,0:00:02:50,4,0,Default,,0,0,0,,Well, well.".encodeToByteArray()
        val output = LibassTrackOutput(sink, recording) { ParsableByteArray(bytes) }
        output.format(Format.Builder().setId("3").setSampleMimeType(MimeTypes.TEXT_SSA).build())
        output.sampleMetadata(1_250_000, C.BUFFER_FLAG_KEY_FRAME, bytes.size, 0, null)
        assertEquals(Triple("3", 1_250L, "4,0,Default,,0,0,0,,Well, well."), events.events.single())
        assertEquals(2_500L, duration)
    }
}

// Only the first class that loads a missing library sees UnsatisfiedLinkError, every later one NoClassDefFoundError.
private val MISSING_LIBRARY = setOf("UnsatisfiedLinkError", "NoClassDefFoundError")
