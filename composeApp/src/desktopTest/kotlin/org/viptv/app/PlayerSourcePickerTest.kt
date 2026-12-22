package org.viptv.app

import kotlinx.coroutines.*
import org.viptv.app.connection.*
import org.viptv.app.features.sources.rowMenu
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class PlayerSourcePickerTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "addon:7", title = "Movie", badges = emptyList())
    private val channel = Card(MediaIdentity("ch-1", "channel", emptyList()), provider_id = "m3u:1", title = "News 24", badges = emptyList())
    private val rows = listOf(SourceCandidate("best", "addon:best", "Best", quality_height = 2160),
        SourceCandidate("broken", "addon:broken", "Broken", quality_height = 1080),
        SourceCandidate("plain", "addon:plain", "Plain", quality_height = 720))
    private val feeds = listOf(SourceCandidate("feed-a", "m3u:1", "Feed A"), SourceCandidate("feed-b", "m3u:1", "Feed B"),
        SourceCandidate("feed-c", "m3u:2", "Feed C"))

    private class Device(fixture: LocalSetupFixture, private val rows: List<SourceCandidate>, private val feeds: List<SourceCandidate>) : LocalConnection by fixture.local {
        @Volatile var discoveries = 0
        @Volatile var liveReads = 0
        @Volatile var opens = 0
        override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
            discoveries++
            publish(SourcesOutcome(rows))
            return SourcesOutcome(rows)
        }
        override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources {
            val ranked = sources.sortedByDescending { it.quality_height }
            return RankedSources(ranked, interimSourceGroups(ranked), bestMatchFullyMatches = true)
        }
        override suspend fun liveSources(profile: String, channel: String): List<SourceCandidate> { liveReads++; return feeds }
        override suspend fun openSource(id: String): PlaybackInput {
            opens++
            if (id == "broken") throw LocalFailure("This source is offline.")
            return PlaybackInput("open-$id", "https://media.example/$id.mp4", profileId = "owner", live = id.startsWith("feed"))
        }
        override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
    }

    private fun flow(block: suspend (ApplicationController, Device) -> Unit) = runBlocking<Unit> {
        val fixture = LocalSetupFixture()
        val device = Device(fixture, rows, feeds)
        val controller = fixture.controller { device }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "owner", localMode = true,
            detail = DetailSnapshot(movie, episodes = emptyList()), detailReturnScreen = Screen.Home, navBack = listOf(BackEntry(Screen.Home)),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
        try { block(controller, device) } finally { fixture.close(controller) }
    }

    private suspend fun ApplicationController.playing(): ApplicationState {
        while (true) { val job = job ?: break; job.join(); if (this.job === job) break }
        awaitState { state.value.playback != null && state.value.screen == Screen.Player }
        return state.value
    }

    private suspend fun ApplicationController.settled(): ApplicationState {
        awaitState { !state.value.findingSources && playerSourcesJob == null }
        return state.value
    }

    @Test fun aLiveChannelListsItsOwnSourcesAndSwitchesInPlaceAtTheLiveEdge() = flow { c, device ->
        val live = PlaybackInput("open-feed-a", "https://media.example/feed-a.m3u8", profileId = "owner", live = true)
        c.livePlaybackChannel = "ch-1"
        c.mutable.value = c.state.value.copy(screen = Screen.Player, playerReturn = Screen.Live, sourceReturnScreen = Screen.Live, detail = null,
            sourceTitle = channel, playback = live, playingSource = feeds.first(), sources = emptyList())
        c.chooseAnotherSource()
        val listed = c.settled()
        assertTrue(listed.playerSources)
        assertEquals(feeds.map { it.id }, listed.sources.map { it.id }, "the picker lists the channel's sources")
        assertEquals(1, device.liveReads)
        assertEquals(0, device.discoveries, "Live never runs stream add-on discovery")
        assertSame(live, listed.playback, "the channel keeps playing while the picker is open")
        c.closePlayerSources()
        c.chooseAnotherSource()
        val reopened = c.settled()
        assertEquals(feeds.map { it.id }, reopened.sources.map { it.id }, "a fully listed channel opens again without a new read")
        assertEquals(1, device.liveReads)
        assertSame(live, reopened.playback, "reopening the picker never reloads the channel")
        c.pickPlayerSource(feeds[2])
        assertFalse(c.state.value.playerSources)
        val replaced = c.playing()
        assertEquals("feed-c", replaced.playingSource?.id)
        assertFalse(replaced.playback!!.startChosen, "Live opens at the live edge")
        c.navigateBack()
        assertEquals(Screen.Live, c.state.value.screen, "the player still exits to Live")
    }

    @Test fun aSourceThatFailsToOpenKeepsThePlayerAndTheFailedRowListed() = flow { c, _ ->
        c.playTitle(movie)
        val playing = c.playing()
        assertEquals("best", playing.playingSource?.id)
        c.chooseAnotherSource()
        c.pickPlayerSource(rows.first { it.id == "broken" })
        awaitState { c.state.value.playbackFailure != null }
        assertEquals(Screen.Player, c.state.value.screen, "the failure page shows in the player")
        assertNull(c.state.value.playback, "the outgoing stream is gone")
        c.chooseAnotherSource()
        val reopened = c.settled()
        assertTrue(reopened.playerSources)
        assertTrue(reopened.sources.any { it.id == "broken" }, "the failed row stays listed")
        assertTrue("broken" in reopened.failedSources())
        c.pickPlayerSource(rows.first { it.id == "plain" })
        val recovered = c.playing()
        assertEquals("plain", recovered.playingSource?.id)
        assertNull(recovered.playbackFailure)
    }

    @Test fun configuringAnAddonFromThePlayerPickerKeepsPlaybackAndReturnsToThePicker() = flow { c, device ->
        c.playTitle(movie)
        val playing = c.playing()
        assertEquals("best", playing.playingSource?.id)
        c.chooseAnotherSource()
        assertTrue(c.state.value.playerSources)
        val menu = c.state.value.playingSource!!.rowMenu(emptyList(), c::configureSource) {}
        val configure = assertNotNull(menu.configure, "the playing source's add-on offers Configure")
        configure()
        val settings = c.state.value
        assertEquals(Screen.Settings, settings.screen, "Configure opens Settings")
        assertTrue(settings.settingsReturnsToPlayer, "Configure stays in the in-player Settings visit")
        assertEquals("Add-ons", settings.settingsEntrySection)
        assertEquals("addon:best", settings.settingsAddonTarget, "the Add-ons page opens on the row's add-on")
        assertTrue(settings.playerSources, "the picker stays open behind Configure")
        assertSame(playing.playback, settings.playback, "playback stays behind Configure")
        assertTrue(settings.paused, "the in-player visit pauses playback behind it")
        c.navigateBack()
        val back = c.state.value
        assertEquals(Screen.Player, back.screen, "Back returns to the player")
        assertTrue(back.playerSources, "the in-player source picker is restored")
        assertSame(playing.playback, back.playback, "playback is not stopped or reopened")
        assertFalse(back.settingsReturnsToPlayer)
        assertNull(back.settingsAddonTarget)
        assertEquals(1, device.opens, "Configure never opened a new stream")
        c.closePlayerSources()
        assertFalse(c.state.value.playerSources)
        assertSame(playing.playback, c.state.value.playback)
        assertEquals(Screen.Player, c.state.value.screen)
    }

    @Test fun aPlayerWithoutListedSourcesDiscoversThemInsideThePicker() = flow { c, device ->
        c.playTitle(movie)
        val playing = c.playing()
        val before = device.discoveries
        c.updateState { it.withoutSourceList() }
        c.chooseAnotherSource()
        val listed = c.settled()
        assertEquals(Screen.Player, listed.screen)
        assertEquals(before + 1, device.discoveries)
        assertEquals(rows.map { it.id }.toSet(), listed.sources.map { it.id }.toSet())
        assertEquals(playing.playingSource?.id, listed.playingSource?.id)
        assertTrue(listed.playingSource?.id in listed.sources.map { it.id }, "the playing source stays listed")
        assertNotNull(listed.playback, "discovery never stops the stream that is playing")
        c.closePlayerSources()
        assertFalse(c.state.value.playerSources)
        assertNotNull(c.state.value.playback)
    }
}
