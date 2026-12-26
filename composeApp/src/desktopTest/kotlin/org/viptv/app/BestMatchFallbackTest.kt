package org.viptv.app

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.viptv.app.connection.*
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class BestMatchFallbackTest {
    private val movie = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "fixture", title = "Movie", badges = emptyList())

    private fun row(id: String, height: Long = 1080, releaseType: String? = null, dynamicRange: List<String> = emptyList()) =
        SourceCandidate(id, "addon:$id", "Source $id", quality_height = height, release_type = releaseType, dynamic_range = dynamicRange, delivery = "direct")

    private class Fallback(fixture: LocalSetupFixture, val rows: List<SourceCandidate>) {
        val opened = RecordedList<String>()
        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                publish(SourcesOutcome(rows))
                return SourcesOutcome(rows)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources))
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                return PlaybackInput(id, "https://media.example.test/$id")
            }
        }
    }

    private fun fallback(rows: List<SourceCandidate>, startDeadlineMillis: Long = 60_000,
        preferences: ProfilePreferences = ProfilePreferences(source_selection = "best"),
        check: suspend (ApplicationController, Fallback) -> Unit) = runTest {
        val fixture = LocalSetupFixture()
        val fake = Fallback(fixture, rows)
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = ApplicationController(scope, fixture.store, localFactory = { fake.device },
            bestMatchNoticeMillis = 20, startDeadlineMillis = startDeadlineMillis)
        controller.capability = { DeviceCapability() }
        controller.local = fake.device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true, detail = DetailSnapshot(movie, episodes = emptyList()),
            preferences = PreferencesSnapshot(preferences = preferences))
        try {
            controller.playTitle(movie)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback != null } }
            check(controller, fake)
        } finally {
            fixture.close(controller)
            scope.cancel()
        }
    }

    private suspend fun awaitPlayback(controller: ApplicationController, id: String) =
        withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playingSource?.id == id && it.playback?.id == id } }

    @Test fun anAdmissionFailureBeforeThePlayerOpensFallsBackWithinTheAttemptLimit() = runTest {
        val fixture = LocalSetupFixture()
        val opened = RecordedList<String>()
        val rows = listOf(row("a"), row("b"))
        val device = object : LocalConnection by fixture.local {
            override suspend fun openSource(id: String): PlaybackInput {
                opened += id
                if (id == "a") throw LocalFailure("Source expired")
                return PlaybackInput(id, "https://media.example/$id", profileId = "default")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = ApplicationController(scope, fixture.store, bestMatchNoticeMillis = 20)
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "default", localMode = true,
            sourceTitle = movie, sources = rows, preferences = PreferencesSnapshot())
        try {
            controller.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), rows.first())
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback?.id == "b" } }
            assertEquals(listOf("a", "b"), opened)
            assertEquals(2, controller.state.value.bestMatch?.attempts)
        } finally { fixture.close(controller); scope.cancel() }
    }

    @Test fun aStartOverFallbackStillStartsFromTheBeginning() = runTest {
        val fixture = LocalSetupFixture()
        val rows = listOf(row("a"), row("b"))
        val device = object : LocalConnection by fixture.local {
            override suspend fun openSource(id: String): PlaybackInput {
                if (id == "a") throw LocalFailure("Source expired")
                return PlaybackInput(id, "https://media.example/$id", positionMillis = 1_200_000, profileId = "default")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = ApplicationController(scope, fixture.store, bestMatchNoticeMillis = 20)
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Sources, selectedProfile = "default", localMode = true,
            sourceTitle = movie, sources = rows, preferences = PreferencesSnapshot())
        try {
            controller.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), rows.first(), startOver = true)
            val fallback = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback?.id == "b" } }
            assertTrue(fallback.playback!!.startChosen, "the fallback keeps the start-over its Best match was opened with")
        } finally { fixture.close(controller); scope.cancel() }
    }

    @Test fun aFailedStartShowsTheNoticeThenOpensTheNextRowThatSurvivesTheHardFilters() =
        fallback(listOf(row("a"), row("cam", 2160, "cam"), row("b"))) { controller, fake ->
            assertEquals(listOf("a"), fake.opened)
            controller.observePlayback(PlayerFact.Failed)
            val notice = controller.state.value.fallbackNotice
            assertNotNull(notice)
            assertEquals("b", notice.next?.id, "The camera release is never a fallback target")
            assertEquals("This source could not play. Trying the next best source…", notice.message)
            assertEquals(PlaybackFailure.Failed, controller.state.value.playbackFailure,
                "Stop leaves the existing failure screen's description")
            awaitPlayback(controller, "b")
            assertNull(controller.state.value.fallbackNotice)
            assertEquals(listOf("a", "b"), fake.opened)
            assertNull(controller.state.value.playbackFailure, "The next attempt clears the failure")
        }

    @Test fun anUndecodableStartNamesTheDecodeReasonAndOpensTheNextSource() =
        fallback(listOf(row("a"), row("b"))) { controller, fake ->
            assertEquals(listOf("a"), fake.opened)
            controller.observePlayback(PlayerFact.Undecodable)
            val notice = controller.state.value.fallbackNotice
            assertNotNull(notice)
            assertEquals("b", notice.next?.id)
            assertEquals("${FALLBACK_REASON_UNDECODABLE}. Trying the next best source…", notice.message)
            assertEquals(PlaybackFailure.Undecodable, controller.state.value.playbackFailure)
            awaitPlayback(controller, "b")
            assertEquals(listOf("a", "b"), fake.opened)
        }

    @Test fun stopKeepsTheFailureScreenAndNeverAdvances() =
        fallback(listOf(row("a"), row("b"))) { controller, fake ->
            controller.observePlayback(PlayerFact.Failed)
            assertNotNull(controller.state.value.fallbackNotice)
            controller.stopBestMatchFallback()
            assertNull(controller.state.value.fallbackNotice)
            assertNull(controller.state.value.bestMatch, "Stop ends the session")
            assertNotNull(controller.state.value.playbackFailure)
            delay(200)
            assertEquals(listOf("a"), fake.opened)
        }

    @Test fun threeFailedStartsReturnToThePickerWithTheBannerAndTheFailedRows() =
        fallback(listOf(row("a"), row("b"), row("c"), row("d"))) { controller, fake ->
            controller.observePlayback(PlayerFact.Failed)
            awaitPlayback(controller, "b")
            controller.observePlayback(PlayerFact.Failed)
            awaitPlayback(controller, "c")
            controller.observePlayback(PlayerFact.Failed)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.screen == Screen.Sources } }
            val state = controller.state.value
            assertNull(state.playback)
            assertNull(state.error)
            assertEquals("3 sources couldn’t start on this device. Choose a source.", state.sourcesBanner())
            assertEquals(listOf("a", "b", "c"), state.failedSources(), "Each failed row keeps its ranked position and label")
            assertTrue(state.bestMatch?.exhausted == true)
            assertEquals(listOf("a", "b", "c"), fake.opened, "The fourth row is never reached")
        }

    @Test fun aManualPickNeverFallsBack() =
        fallback(listOf(row("a"), row("b"))) { controller, fake ->
            controller.playSource(controller.state.value.sources.first { it.id == "b" })
            awaitPlayback(controller, "b")
            controller.observePlayback(PlayerFact.Failed)
            assertNull(controller.state.value.fallbackNotice)
            assertNotNull(controller.state.value.playbackFailure)
            delay(200)
            assertEquals(listOf("a", "b"), fake.opened)
        }

    @Test fun aFailureAfterTheFirstFrameNeverSwitchesSource() =
        fallback(listOf(row("a"), row("b"))) { controller, fake ->
            controller.observePlayback(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
            assertTrue(controller.firstFrameSeen, "A presented frame starts the session")
            controller.observePlayback(PlayerFact.Failed)
            assertNull(controller.state.value.fallbackNotice, "A mid-playback stall keeps the existing failure behaviour")
            delay(200)
            assertEquals(listOf("a"), fake.opened)
        }

    @Test fun audioStartingBeforeAVideoDecodeFailureStillFallsBack() =
        fallback(listOf(row("a"), row("b"))) { controller, fake ->
            assertEquals(listOf("a"), fake.opened)
            controller.observePlayback(PlayerFact.Status("Playing"))
            controller.observePlayback(PlayerFact.Progress(0, 800_000))
            assertFalse(controller.firstFrameSeen, "Reaching STATE_READY with audio is not a video frame")
            controller.observePlayback(PlayerFact.Undecodable)
            val notice = controller.state.value.fallbackNotice
            assertNotNull(notice, "A video decoder error before a video frame still starts the fallback")
            assertEquals("b", notice.next?.id)
            awaitPlayback(controller, "b")
        }

    @Test fun aDolbyVisionDecodeFailureDemotesTheOtherRiskyRows() =
        fallback(listOf(row("a", 2160, "web_dl", listOf("dv")), row("b", 2160, "web_dl", listOf("dv")), row("c"))) { controller, fake ->
            controller.observePlayback(PlayerFact.Undecodable)
            assertEquals("c", controller.state.value.fallbackNotice?.next?.id)
            awaitPlayback(controller, "c")
        }

    @Test fun noFirstFrameWithinTheStartupDeadlineFailsTheStart() =
        fallback(listOf(row("a"), row("b")), startDeadlineMillis = 120) { controller, fake ->
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.fallbackNotice != null } }
            assertEquals("This source did not start. Trying the next best source…", controller.state.value.fallbackNotice?.message)
            awaitPlayback(controller, "b")
            assertEquals(listOf("a", "b"), fake.opened)
        }

    @Test fun theStartupDeadlineSparesADeviceThatIsStillDecoding() =
        fallback(listOf(row("a"), row("b")), startDeadlineMillis = 120) { controller, fake ->
            controller.observePlayback(PlayerFact.Status("Opening"))
            for (frames in 0L..60L) { controller.observePlayback(PlayerFact.Working(1_000, frames, fed = true)); delay(10) }
            assertNull(controller.state.value.fallbackNotice)
            assertNull(controller.state.value.playbackFailure)
            assertEquals(listOf("a"), fake.opened)
        }

    @Test fun theStartupDeadlineSparesAStartTheDeviceIsHoldingUp() {
        for (held in listOf(PlayerFact.Working(1_000, 0, fed = true), PlayerFact.Working(0, 0, fed = false, silentMillis = 6_000)))
            fallback(listOf(row("a"), row("b")), startDeadlineMillis = 120) { controller, fake ->
                controller.observePlayback(PlayerFact.Status("Opening"))
                controller.observePlayback(held)
                delay(29_000)
                assertNull(controller.state.value.playbackFailure, "$held")
                delay(2_000)
                assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "$held")
                delay(60_000)
                assertEquals(listOf("a"), fake.opened.snapshot(), "$held")
            }
    }

    @Test fun nothingMovesToAnotherSourceAfterADeviceFailure() {
        for (first in listOf(null, PlayerFact.Stuck)) for (late in listOf(PlayerFact.Stuck, PlayerFact.Failed, PlayerFact.Undecodable))
            fallback(listOf(row("a"), row("b"))) { controller, fake ->
                controller.observePlayback(PlayerFact.Status("Opening"))
                if (first == null) for (loaded in 0L..31L) { controller.observePlayback(PlayerFact.Working(loaded, 0, fed = true)); delay(1_000) }
                else controller.observePlayback(first)
                assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "$first")
                controller.observePlayback(late)
                delay(60_000)
                assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure, "$first, then $late")
                assertNull(controller.state.value.fallbackNotice, "$first, then $late")
                assertEquals(listOf("a"), fake.opened.snapshot(), "$first, then $late")
            }
    }

    @Test fun aSecondReportOfOnePlayerCostsTheNextSourceNothing() =
        fallback(listOf(row("a"), row("b"), row("c"))) { controller, fake ->
            controller.observePlayback(PlayerFact.Failed)
            controller.observePlayback(PlayerFact.Failed)
            assertEquals(listOf("a"), controller.state.value.failedOpens)
            awaitPlayback(controller, "b")
            assertEquals(listOf("a", "b"), fake.opened.snapshot())
        }

    @Test fun theStartupDeadlineEndsAStartWhoseSourceIsStillSending() =
        fallback(listOf(row("a"), row("b")), startDeadlineMillis = 120) { controller, fake ->
            controller.observePlayback(PlayerFact.Status("Opening"))
            for (loaded in 0L..11L) { controller.observePlayback(PlayerFact.Working(loaded, 0, fed = false)); delay(10) }
            awaitPlayback(controller, "b")
            assertEquals(listOf("a", "b"), fake.opened)
        }

    @Test fun aDeviceThatShowsNothingNeverMovesToAnotherSource() =
        fallback(listOf(row("a"), row("b"))) { controller, fake ->
            controller.observePlayback(PlayerFact.Status("Opening"))
            for (loaded in 0L..31L) { controller.observePlayback(PlayerFact.Working(loaded, 0, fed = true)); delay(1_000) }
            assertEquals(PlaybackFailure.DeviceStalled, controller.state.value.playbackFailure)
            assertNull(controller.state.value.fallbackNotice)
            delay(60_000)
            assertEquals(listOf("a"), fake.opened)
        }

    @Test fun theNoAudioNoticeNamesThePreferredLanguageAndNeedsReportedTracks() {
        val tracks = org.viptv.app.player.PlaybackTracks(audio = listOf(
            org.viptv.app.player.PlaybackTrack(1, "English", true, "en"),
            org.viptv.app.player.PlaybackTrack(2, "English 5.1", false, "en-US")))
        assertEquals("This source has no French audio.", missingAudioNotice("fr", tracks))
        assertNull(missingAudioNotice("en", tracks))
        assertNull(missingAudioNotice("EN-gb", tracks))
        assertNull(missingAudioNotice(null, tracks), "Original language is unknown to the client")
        assertNull(missingAudioNotice("fr", org.viptv.app.player.PlaybackTracks()), "Tracks without languages prove nothing")
    }

    @Test fun aDismissedNoAudioNoticeStaysGoneForThatPlayback() =
        fallback(listOf(row("a"), row("b")), preferences = ProfilePreferences(source_selection = "best", preferred_audio_language = "eng")) { controller, _ ->
            val japanese = org.viptv.app.player.PlayerFact.Tracks(org.viptv.app.player.PlaybackTracks(audio = listOf(
                org.viptv.app.player.PlaybackTrack(1, "Japanese", true, "jpn"))))
            controller.observePlayback(japanese)
            assertEquals("This source has no English audio.", controller.state.value.audioNotice)
            controller.dismissAudioNotice()
            assertNull(controller.state.value.audioNotice)
            controller.observePlayback(japanese)
            assertNull(controller.state.value.audioNotice, "Later track reports do not bring it back")
        }

    @Test fun theNoAudioNoticeReadsEveryFormOfTheLanguageAndNeedsEveryTrackKnown() {
        fun tracks(vararg languages: String?) = org.viptv.app.player.PlaybackTracks(audio = languages.mapIndexed { index, language ->
            org.viptv.app.player.PlaybackTrack(index, "Track $index", index == 0, language) })
        for (preference in listOf("eng", "en", "English")) {
            for (reported in listOf(tracks("en"), tracks("eng"), tracks("jpn", "eng"))) assertNull(missingAudioNotice(preference, reported), "$preference $reported")
            assertEquals("This source has no English audio.", missingAudioNotice(preference, tracks("jpn")), preference)
            assertNull(missingAudioNotice(preference, tracks("jpn", "und")), "An undetermined track may be English")
            assertNull(missingAudioNotice(preference, tracks("jpn", null)), "An untagged track may be English")
        }
    }

    @Test fun failedRowsKeepTheirRankedPositionsAndGroups() {
        val ranked = listOf(row("a"), row("b"), row("c"))
        val groups = interimSourceGroups(ranked)
        val rows = org.viptv.app.features.sources.sourceListRows(ranked, groups, listOf("a"))
        assertEquals(listOf("a", "b", "c"), rows.map { it.source.id })
        assertEquals(listOf(true, false, false), rows.map { it.didntStart })
        assertTrue(rows.first().bestMatch, "The marker does not move off the row that failed")
    }

    @Test fun theNextSourceSavesTheLivePositionBeforeItOpens() = runTest {
        val fixture = LocalSetupFixture()
        val rows = listOf(row("a"), row("b"))
        val events = RecordedList<String>()
        var saved: Long? = null
        val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit): SourcesOutcome {
                publish(SourcesOutcome(rows))
                return SourcesOutcome(rows)
            }
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext): RankedSources =
                RankedSources(sources, interimSourceGroups(sources))
            override suspend fun openSource(id: String): PlaybackInput {
                events += "open:$id"
                return PlaybackInput(id, "https://media.example.test/$id", positionMillis = saved ?: 0L)
            }
            override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) {
                saved = positionMillis
                events += "save:$positionMillis"
            }
        }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = ApplicationController(scope, fixture.store, localFactory = { device })
        controller.capability = { DeviceCapability() }
        controller.local = device
        controller.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "default", localMode = true, detail = DetailSnapshot(movie, episodes = emptyList()),
            preferences = PreferencesSnapshot(preferences = ProfilePreferences(source_selection = "best")))
        try {
            controller.playTitle(movie)
            withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback?.id == "a" } }
            controller.observePlayback(PlayerFact.Progress(123_456, 800_000))
            controller.playNextSource()
            val switched = withTimeout(WAIT_TIMEOUT) { controller.state.first { it.playback?.id == "b" } }
            assertEquals(listOf("open:a", "save:123456", "open:b"), events)
            assertEquals(123_456L, switched.playback!!.positionMillis, "The next source resumes from the live position")
        } finally {
            fixture.close(controller)
            scope.cancel()
        }
    }
}
