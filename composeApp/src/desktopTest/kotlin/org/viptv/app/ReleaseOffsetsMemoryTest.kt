package org.viptv.app

import org.viptv.app.connection.*
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class ReleaseOffsetsMemoryTest {
    private val authorizedRelease = "a".repeat(64)
    private val differentEdit = "b".repeat(64)
    private val strongFingerprint = "f".repeat(64)
    private val series = Card(MediaIdentity("show", "series", emptyList()), provider_id = "addon:1", title = "Show", badges = emptyList())
    private fun episode(number: Long) = series.copy(
        identity = MediaIdentity("show:1:$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        parent_identity = series.identity, title = "Episode $number")
    private fun row(id: String, provider: String = "addon:a", binge: String? = null, fingerprint: String? = null) =
        SourceCandidate(id, provider, "Source $id", binge_group = binge, source_fingerprint = fingerprint,
            delivery = "direct".takeIf { provider.startsWith("vsources:") })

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
        val release = assertNotNull(exactTimingRelease("default", episode(1), row("e1", provider = "vsources:12", fingerprint = strongFingerprint)))
        val book = SourceMemoryBook(memory)
        book.rememberTimingOffset(release, "exact:audio:1", "exact:subtitle-content:digest", 118_500_000L)
        book.rememberTimingOffset(release, "exact:audio:1", null, 118_500_000L)
        book.rememberTimingOffset(release, "session:unknown", "exact:subtitle-content:digest", 118_500_000L)
        val reopened = SourceMemoryBook(memory)
        assertEquals(118_500_000L, reopened.timingOffset(release, "exact:audio:1", "exact:subtitle-content:digest"))
        assertEquals(10_000_000L, reopened.timingOffset(release, "exact:audio:1", null))
        assertNull(reopened.timingOffset(release, "session:unknown", "exact:subtitle-content:digest"))
    }

    @Test fun coarseHttpSignaturesCannotCarryTimingBetweenTwoSourceIdentifiers() {
        val first = row("grant-first", fingerprint = strongFingerprint).copy(delivery = "direct")
        val different = first.copy(id = "grant-different")
        val card = episode(1)
        assertNull(exactTimingRelease("default", card, first))
        assertNotEquals(playbackTimingRelease("default", card, first), playbackTimingRelease("default", card, different))
        assertEquals(playbackTimingRelease("default", card, first), playbackTimingRelease("default", card, first.copy()))
        val unresolved = first.copy(delivery = "torrent", provider_id = "vsources:7")
        assertNull(exactTimingRelease("default", card, unresolved))
        assertNull(exactTimingRelease("default", card, unresolved.copy(delivery = null)))
        assertNotNull(exactTimingRelease("default", card, unresolved, authorizedRelease))
        assertNull(playbackTimingRelease("default", card, first.copy(provider_id = "vsources:3"),
            allowProviderFingerprint = false).stableIdentity)
    }

    @Test fun aVerifiedReleaseCanRefreshItsGrantButCannotCrossEditsOrEditions() {
        val first = row("grant-first", fingerprint = strongFingerprint).copy(delivery = "direct")
        val refreshed = first.copy(id = "grant-refresh")
        val card = episode(1)
        val directorCut = card.copy(identity = card.identity.copy(edition = "director-cut"))
        val book = SourceMemoryBook(Memory())
        val key = assertNotNull(exactTimingRelease("default", card, first, authorizedRelease))
        book.rememberTimingOffset(key, "exact:audio:1", "exact:subtitle-content:caption", 600_000)
        assertEquals(key, exactTimingRelease("default", card, refreshed, authorizedRelease))
        assertEquals(playbackTimingRelease("default", card, first, authorizedRelease),
            playbackTimingRelease("default", card, refreshed, authorizedRelease))
        assertNotEquals(playbackTimingRelease("default", card, first, authorizedRelease),
            playbackTimingRelease("default", card, refreshed, differentEdit))
        for (unsafe in listOf(exactTimingRelease("default", card, refreshed, differentEdit),
                exactTimingRelease("default", directorCut, refreshed, authorizedRelease),
                exactTimingRelease("guest", card, refreshed, authorizedRelease))) {
            assertNull(book.timingOffset(assertNotNull(unsafe), "exact:audio:1", "exact:subtitle-content:caption"))
        }
        assertNull(exactTimingRelease("default", card, first, "https://source.example/private"))
    }

    @Test fun playbackAudioAndCanonicalCaptionMustBothBeKnownForGatewayTimingMemory() {
        val release = assertNotNull(exactTimingRelease("default", episode(1), row("grant"), authorizedRelease))
        val book = SourceMemoryBook(Memory())
        val candidate = SubtitleCandidate("caption", "addon:1", "en", "English dialogue")
        fun captionPlayback(token: String?, content: String, audio: Int) =
            PlaybackInput("lease", "https://media.example/index.m3u8", providerSubtitles = listOf(candidate)).apply {
                authorizedTimingRelease = token
                gatewayAudioIdentity = GatewayAudioIdentity(audio, "ja")
                identifyProviderTiming(candidate.id, content)
                subtitleSync.readManual = { book.timingOffset(release, it.audio, it.subtitle) }
                subtitleSync.writeManual = { identity, delay -> book.rememberTimingOffset(release, identity.audio, identity.subtitle, delay) }
                reportTimingTracks(PlaybackTracks(subtitles = providerTracks(candidate.id)))
            }
        val first = captionPlayback(authorizedRelease, "matching", 5)
        first.subtitleSync.manualDelay(900_000)
        val nextBeforeRender = captionPlayback(authorizedRelease, "matching", 5)
        assertNull(nextBeforeRender.subtitleSync.requests.value.timing.manualUs)
        first.subtitleSync.rendered(first.subtitleSync.requests.value, 0)
        assertEquals(900_000L, captionPlayback(authorizedRelease, "matching", 5).subtitleSync.requests.value.timing.manualUs)
        assertNull(captionPlayback(null, "matching", 5).subtitleSync.requests.value.timing.manualUs)
        assertNull(captionPlayback(authorizedRelease, "matching", 7).subtitleSync.requests.value.timing.manualUs)
        assertNull(captionPlayback(authorizedRelease, "different", 5).subtitleSync.requests.value.timing.manualUs)
    }

    @Test fun playbackRestoresOnlyAnAcknowledgedOffsetOnTheExactEpisodeAndTracks() {
        val fixture = LocalSetupFixture()
        val device = object : LocalConnection by fixture.local {
            override suspend fun openSource(id: String): PlaybackInput = PlaybackInput(id, "https://media.example/$id", profileId = "default")
                .also { it.authorizedTimingRelease = authorizedRelease }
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
            val first = play(episode(1), row("e1", provider = "vsources:12", binge = "release", fingerprint = strongFingerprint))
            first.offsets.shiftAudio(300_000)
            first.offsets.shiftSubtitle(-500_000)
            first.offsets.audioRendered(first.offsets.audioRequests.value)
            first.subtitleSync.rendered(first.subtitleSync.requests.value, 10_000_000L)
            assertEquals("e1", controller.state.value.playback?.id)
            fixture.clock.act { controller.closePlayer() }

            val reopened = play(episode(1), row("e1-again", provider = "vsources:12", binge = "release", fingerprint = strongFingerprint))
            assertEquals(300_000L, reopened.offsets.audioUs)
            assertEquals(-500_000L, reopened.offsets.subtitleUs)
            reopened.reportTimingTracks(tracks(2))
            assertEquals(0L, reopened.offsets.audioUs)
            assertEquals(0L, reopened.offsets.subtitleUs)
            fixture.clock.act { controller.closePlayer() }

            val other = play(episode(2), row("e2", provider = "vsources:12", binge = "release", fingerprint = strongFingerprint))
            assertEquals(0L, other.offsets.audioUs)
            assertEquals(0L, other.offsets.subtitleUs)
        } finally { fixture.close(controller) }
    }
}
