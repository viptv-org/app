package org.viptv.app.player

import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.viptv.app.RecordedList
import kotlin.test.*

internal fun mediaState(
    title: String = "Example film",
    artist: String? = null,
    album: String? = null,
    live: Boolean = false,
    paused: Boolean = false,
    positionMillis: Long = 30_000,
    durationMillis: Long = 120_000,
    rate: Double = 1.0,
    seekable: Boolean = !live,
    next: Boolean = false,
    previous: Boolean = false,
    artwork: String? = null,
): MediaSessionState = requireNotNull(mediaSessionState(MediaSessionSnapshot(
    metadata = MediaSessionMetadata(title, artist, album, artwork = listOfNotNull(artwork?.let { MediaSessionArtwork(it, "512x768") })),
    live = live,
    ended = false,
    stopped = false,
    paused = paused,
    positionMillis = positionMillis,
    durationMillis = durationMillis,
    playbackRate = rate,
    seekable = seekable,
    next = next,
    previous = previous,
)))

internal fun pngImage(width: Int, height: Int): ByteArray = Bitmap().use { bitmap ->
    bitmap.allocN32Pixels(width, height)
    Image.makeFromBitmap(bitmap).use { image -> image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes } }
}

class SystemMediaSessionTest {
    private class FakeControls(val listener: SystemMediaListener) : SystemMediaControls {
        val published = RecordedList<PublishedMedia>()
        var closed = false
        val last get() = published.last()
        override fun publish(media: PublishedMedia) { published += media }
        override fun close() { closed = true }
    }

    private var now = 0L
    private val opened = RecordedList<FakeControls>()
    private val calls = RecordedList<String>()
    private val callbacks = DesktopMediaCallbacks(
        play = { calls += "play" },
        pause = { calls += "pause" },
        seekTo = { calls += "seek $it" },
        next = { calls += "next" },
        previous = { calls += "previous" },
    )

    private fun session(refreshMillis: Long? = null) =
        SystemMediaSession(refreshMillis, { now }) { listener -> FakeControls(listener).also { opened += it } }

    private fun answers(state: MediaSessionState): Map<DesktopMediaCommand, String?> {
        val session = session()
        session.update(state, callbacks)
        return DesktopMediaCommand.entries.associateWith { command ->
            calls.clear()
            opened.last().listener.command(command, 45_000)
            calls.singleOrNull()
        }.also { session.release() }
    }

    @Test fun aFilmPlaysPausesAndSeeksButHasNoNextOrPrevious() {
        assertEquals(mapOf(
            DesktopMediaCommand.Play to "play",
            DesktopMediaCommand.Pause to "pause",
            DesktopMediaCommand.TogglePlayPause to "pause",
            DesktopMediaCommand.NextTrack to null,
            DesktopMediaCommand.PreviousTrack to null,
            DesktopMediaCommand.ChangePosition to "seek 45000",
            DesktopMediaCommand.SeekForward to "seek 40000",
            DesktopMediaCommand.SeekBackward to "seek 20000",
        ), answers(mediaState()))
    }

    @Test fun anEpisodeInTheMiddleOfASeasonAlsoMovesBetweenEpisodes() {
        val answers = answers(mediaState(artist = "Example Show", album = "S1 E2", paused = true, next = true, previous = true))
        assertEquals("next", answers[DesktopMediaCommand.NextTrack])
        assertEquals("previous", answers[DesktopMediaCommand.PreviousTrack])
        assertEquals("play", answers[DesktopMediaCommand.TogglePlayPause])
        assertEquals("seek 45000", answers[DesktopMediaCommand.ChangePosition])
    }

    @Test fun aLiveChannelChangesChannelsButNeverSeeks() {
        assertEquals(mapOf(
            DesktopMediaCommand.Play to "play",
            DesktopMediaCommand.Pause to "pause",
            DesktopMediaCommand.TogglePlayPause to "pause",
            DesktopMediaCommand.NextTrack to "next",
            DesktopMediaCommand.PreviousTrack to "previous",
            DesktopMediaCommand.ChangePosition to null,
            DesktopMediaCommand.SeekForward to null,
            DesktopMediaCommand.SeekBackward to null,
        ), answers(mediaState(live = true, next = true, previous = true)))
    }

    @Test fun onlyTheCommandsThatActAreOffered() {
        for (state in listOf(mediaState(), mediaState(next = true), mediaState(live = true, previous = true), mediaState(seekable = false),
            mediaState(durationMillis = 0, seekable = true))) {
            assertEquals(answers(state).filterValues { it != null }.keys, offeredCommands(state))
        }
    }

    @Test fun aRelativeSeekStaysInsideTheTitle() {
        val session = session()
        session.update(mediaState(), callbacks)
        val listener = opened.single().listener
        listener.seekBy(15_000)
        listener.seekBy(-60_000)
        listener.seekBy(600_000)
        session.update(mediaState(live = true), callbacks)
        listener.seekBy(15_000)
        assertEquals(listOf("seek 45000", "seek 0", "seek 120000"), calls.snapshot())
    }

    @Test fun nothingOpensUntilATitlePlaysAndSteadyPlaybackPublishesOnce() {
        val session = session()
        session.update(null, callbacks)
        assertEquals(0, opened.size)
        repeat(20) { second ->
            now = second * 1_000L
            session.update(mediaState(positionMillis = now), callbacks)
        }
        assertEquals(1, opened.single().published.size)
        session.update(mediaState(positionMillis = now, paused = true), callbacks)
        assertFalse(opened.single().last.playing)
        assertEquals(2, opened.single().published.size)
    }

    @Test fun aTimelineThatDoesNotMoveByItselfIsRefreshedOnlyWhilePlaying() {
        val session = session(refreshMillis = 5_000)
        repeat(11) { second ->
            now = second * 1_000L
            session.update(mediaState(positionMillis = now), callbacks)
        }
        assertEquals(listOf(0L, 5_000L, 10_000L), opened.single().published.map { it.positionMillis(now = 0) })
        session.update(mediaState(positionMillis = now, paused = true), callbacks)
        now += 60_000
        session.update(mediaState(positionMillis = 10_000, paused = true), callbacks)
        assertEquals(4, opened.single().published.size)
    }

    private fun PublishedMedia.positionMillis(now: Int) = positionMillis(now.toLong())

    @Test fun thePublishedPositionMovesWithTheClockWhilePlaying() {
        now = 1_000
        val session = session()
        session.update(mediaState(rate = 1.5), callbacks)
        val playing = opened.single().last
        assertEquals(30_000, playing.positionMillis(1_000L))
        assertEquals(33_000, playing.positionMillis(3_000L))
        assertEquals(120_000, playing.positionMillis(900_000L))
        assertEquals(1.5, playing.speed)
        session.update(mediaState(rate = 1.5, paused = true), callbacks)
        assertEquals(30_000, opened.single().last.positionMillis(900_000L))
        assertEquals(1.5, opened.single().last.speed)
    }

    @Test fun artworkIsPublishedOnlyWithTheTitleItBelongsTo() {
        val session = session()
        val first = MediaSessionArtwork("https://media.example/first.webp", "512x768")
        session.setArtwork(first, byteArrayOf(1))
        session.update(mediaState(artwork = first.url), callbacks)
        val controls = opened.single()
        assertContentEquals(byteArrayOf(1), controls.last.artwork)
        session.update(mediaState(title = "Second film", artwork = "https://media.example/second.webp"), callbacks)
        assertNull(controls.last.artwork)
        session.setArtwork(MediaSessionArtwork("https://media.example/second.webp", "512x768"), byteArrayOf(2))
        assertContentEquals(byteArrayOf(2), controls.last.artwork)
        session.update(mediaState(title = "Third film"), callbacks)
        assertNull(controls.last.artwork)
        assertEquals(3, controls.published.map { it.track }.distinct().size)
    }

    @Test fun endingClosesTheControlsAndTheNextTitleOpensNewOnes() {
        val session = session()
        session.update(mediaState(), callbacks)
        val first = opened.single()
        first.listener.opened()
        assertTrue(session.available.value)
        session.update(null, callbacks)
        assertTrue(first.closed)
        assertFalse(session.available.value)

        session.update(mediaState(title = "Second film"), callbacks)
        val second = opened.last()
        assertNotSame(first, second)
        second.listener.opened()
        first.listener.lost()
        first.listener.command(DesktopMediaCommand.Pause)
        assertTrue(session.available.value)
        assertEquals(emptyList(), calls.snapshot())
        second.listener.lost()
        assertFalse(session.available.value)
    }

    @Test fun aReleasedSessionStaysSilent() {
        val session = session()
        session.update(mediaState(), callbacks)
        val controls = opened.single()
        session.release()
        assertTrue(controls.closed)
        controls.listener.command(DesktopMediaCommand.Pause)
        controls.listener.opened()
        session.update(mediaState(title = "Second film"), callbacks)
        session.setArtwork(MediaSessionArtwork("https://media.example/a.webp", null), byteArrayOf(1))
        assertEquals(1, opened.size)
        assertEquals(1, controls.published.size)
        assertEquals(emptyList(), calls.snapshot())
        assertFalse(session.available.value)
    }

    @Test fun quittingReleasesEverySessionOnce() {
        var releases = 0
        val session = object : DesktopMediaSession {
            override val available = MutableStateFlow(true)
            override fun update(state: MediaSessionState?, callbacks: DesktopMediaCallbacks) = Unit
            override fun setArtwork(artwork: MediaSessionArtwork?, bytes: ByteArray?) = Unit
            override fun release() { releases++ }
        }
        DesktopMediaSessions.opened(session)
        DesktopMediaSessions.releaseAll()
        DesktopMediaSessions.release(session)
        assertEquals(1, releases)
    }

    @Test fun artworkIsReencodedAsABoundedPng() {
        val small = requireNotNull(mediaArtworkPng(pngImage(300, 450)))
        Image.makeFromEncoded(small).use { assertEquals(300 to 450, it.width to it.height) }
        val large = requireNotNull(mediaArtworkPng(pngImage(1500, 3000)))
        Image.makeFromEncoded(large).use { assertEquals(512 to 1024, it.width to it.height) }
        assertContentEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), large.copyOf(4))
        assertNull(mediaArtworkPng(byteArrayOf(1, 2, 3)))
    }

    @Test fun windowsButtonsMapToTheSharedCommands() {
        assertEquals(listOf(
            DesktopMediaCommand.Play, DesktopMediaCommand.Pause, DesktopMediaCommand.Pause, null,
            DesktopMediaCommand.SeekForward, DesktopMediaCommand.SeekBackward,
            DesktopMediaCommand.NextTrack, DesktopMediaCommand.PreviousTrack, null,
        ), (0..8).map(SmtcButton::command))
    }

    @Test fun windowsShowsTheShowAndEpisodeOnOneLine() {
        fun subtitle(artist: String?, album: String?) =
            smtcSubtitle(requireNotNull(desktopNowPlayingInfo(mediaState(artist = artist, album = album))))
        assertEquals("Example Show · S1 E2", subtitle("Example Show", "S1 E2"))
        assertEquals("Example Show", subtitle("Example Show", null))
        assertEquals("", subtitle(null, " "))
    }

    @Test fun windowsIdentifiersUseTheComByteOrder() {
        assertEquals("d8ff4b99d2ff4b11", guidBytes("994bffd8-ffd2-114b-0000-000000000000").copyOf(8).toHexString())
        assertEquals("c000000000000046", guidBytes("00000000-0000-0000-c000-000000000046").copyOfRange(8, 16).toHexString())
    }
}
