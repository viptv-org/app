package org.viptv.app

import org.viptv.app.connection.*
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ReleaseOffsetsMemoryTest {
    private val series = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private fun episode(number: Long) = series.copy(
        identity = MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity, title = "Episode $number")
    private fun row(id: String, provider: String = "addon:a", binge: String? = null, fingerprint: String? = null) =
        SourceCandidate(id, provider, "Source $id", binge_group = binge, source_fingerprint = fingerprint)

    private class Memory(var raw: String? = null) : SourceMemoryStore {
        override fun read(): String? = raw
        override fun write(value: String) { raw = value }
    }

    @Test fun theBookKeysByProviderAndBingeGroupElseFingerprint() {
        val memory = Memory()
        val book = SourceMemoryBook(memory)
        book.rememberOffsets("default", row("e1", binge = "subsplease-1080"), TimingOffsets(300_000, -1_200_000))
        book.rememberOffsets("default", row("f1", provider = "addon:b", fingerprint = "abc"), TimingOffsets(audioUs = -400_000))
        val restarted = SourceMemoryBook(memory)
        assertEquals(TimingOffsets(300_000, -1_200_000), restarted.offsets("default", row("e2", binge = "subsplease-1080")))
        assertEquals(TimingOffsets(), restarted.offsets("default", row("e2", provider = "addon:c", binge = "subsplease-1080")))
        assertEquals(TimingOffsets(), restarted.offsets("default", row("e2", binge = "other-group")))
        assertEquals(TimingOffsets(), restarted.offsets("guest", row("e2", binge = "subsplease-1080")))
        assertEquals(TimingOffsets(audioUs = -400_000), restarted.offsets("default", row("f2", provider = "addon:x", fingerprint = "abc")))
        assertEquals(TimingOffsets(), restarted.offsets("default", row("plain")))
        restarted.rememberOffsets("default", row("e3", binge = "subsplease-1080"), TimingOffsets())
        assertEquals(TimingOffsets(), SourceMemoryBook(memory).offsets("default", row("e4", binge = "subsplease-1080")))
    }

    @Test fun exactProviderTimingKeepsItsSeparateStorageRange() {
        val memory = Memory()
        val release = assertNotNull(exactTimingRelease("default", episode(1), row("e1", fingerprint = "file")))
        val book = SourceMemoryBook(memory)
        book.rememberTimingOffset(release, "exact:audio:1", "exact:subtitle-content:digest", 118_500_000L)
        book.rememberTimingOffset(release, "exact:audio:1", null, 118_500_000L)
        book.rememberTimingOffset(release, "session:unknown", "exact:subtitle-content:digest", 118_500_000L)
        val reopened = SourceMemoryBook(memory)
        assertEquals(118_500_000L, reopened.timingOffset(release, "exact:audio:1", "exact:subtitle-content:digest"))
        assertEquals(10_000_000L, reopened.timingOffset(release, "exact:audio:1", null))
        assertNull(reopened.timingOffset(release, "session:unknown", "exact:subtitle-content:digest"))
    }

    @Test fun playbackRestoresOnlyAnAcknowledgedOffsetOnTheExactEpisodeAndTracks() {
        val fixture = LocalSetupFixture()
        val device = object : LocalConnection by fixture.local {
            override suspend fun openSource(id: String): PlaybackInput = PlaybackInput(id, "https://media.example/$id", profileId = "default")
            override suspend fun profilePreferences(profile: String): PreferencesSnapshot = PreferencesSnapshot()
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }).also {
            it.local = device
            it.sourceMemory = SourceMemoryBook(Memory())
            it.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true,
                preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "ask")))
        }
        val subtitle = PlaybackTrack(3, "English", true, "en", timingIdentity = "exact:test:subtitle:3")
        fun tracks(audio: Int) = PlaybackTracks(listOf(PlaybackTrack(audio, "Audio", true, timingIdentity = "exact:test:audio:$audio")), listOf(subtitle))
        fun play(card: Card, source: SourceCandidate): PlaybackInput {
            fixture.clock.act {
                controller.updateState { it.copy(sourceTitle = card, sources = listOf(source)) }
                controller.playSource(source)
            }
            fixture.clock.until { controller.state.value.playback?.id == source.id }
            return requireNotNull(controller.state.value.playback).also { it.reportTimingTracks(tracks(1)) }
        }
        try {
            val first = play(episode(1), row("e1", binge = "release", fingerprint = "file"))
            first.offsets.shiftAudio(300_000)
            first.offsets.shiftSubtitle(-500_000)
            first.offsets.audioRendered(first.offsets.audioRequests.value)
            first.subtitleSync.rendered(first.subtitleSync.requests.value, 10_000_000L)
            assertEquals("e1", controller.state.value.playback?.id)
            fixture.clock.act { controller.closePlayer() }

            val reopened = play(episode(1), row("e1-again", binge = "release", fingerprint = "file"))
            assertEquals(300_000L, reopened.offsets.audioUs)
            assertEquals(-500_000L, reopened.offsets.subtitleUs)
            reopened.reportTimingTracks(tracks(2))
            assertEquals(0L, reopened.offsets.audioUs)
            assertEquals(0L, reopened.offsets.subtitleUs)
            fixture.clock.act { controller.closePlayer() }

            val other = play(episode(2), row("e2", binge = "release", fingerprint = "file"))
            assertEquals(0L, other.offsets.audioUs)
            assertEquals(0L, other.offsets.subtitleUs)
        } finally { fixture.close(controller) }
    }
}
