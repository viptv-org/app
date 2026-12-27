package org.viptv.app

import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.viptv.app.connection.*
import org.viptv.app.downloads.*
import org.viptv.app.player.*
import org.viptv.app.state.*
import org.viptv.engine.wire.*
import kotlin.test.*

class SubtitlePickCarriesOnTest {
    private val series = show("series")
    private val other = show("other")
    private val english = PlaybackTrack(0, "English", false, "en")
    private val spanish = PlaybackTrack(1, "Spanish", false, "es")
    private val signs = PlaybackTrack(2, "Signs & Songs · Spanish", false, "es", name = "Signs & Songs", forced = true)
    private val file = listOf(english, spanish, signs)
    private val harbor = SubtitleCandidate("harbor", "addon:harbor", "es", "Spanish · Harbor")
    private val orbit = SubtitleCandidate("orbit", "addon:orbit", "es", "Spanish · Orbit")
    private val always = ProfilePreferences(source_selection = "best", preferred_subtitle_language = "en", subtitle_mode = "always")
    private val off = PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null)

    private fun show(id: String) = Card(MediaIdentity(id, "series", emptyList()), provider_id = "test", title = "Quiet Orbit", badges = emptyList())
    private fun episode(number: Long, of: Card = series) = of.copy(identity = MediaIdentity("${of.identity.id}-$number", "series", emptyList(),
        EpisodeCoordinates("aired", 1, number)), parent_identity = of.identity, title = "Episode $number")
    private fun details(show: Card) = DetailSnapshot(show, episodes = (1L..5L).map { episode(it, show) })
    private fun release(card: Card) = SourceCandidate("${card.identity.id}-release", "addon:release", "Harbor release", quality_height = 1080)
    private fun select(track: PlaybackTrack) = PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, track.id)
    private fun select(input: PlaybackInput, candidate: SubtitleCandidate) =
        PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, input.providerTrackId(candidate.id))

    private fun download(card: Card, subtitles: List<SubtitleCandidate>) = DownloadRecord(downloadId("one", card), "one", card, state = DownloadState.Completed,
        source = release(card), bytesDone = 10, bytesTotal = 10, url = "https://media.example/${card.identity.id}.mkv", addedAtMillis = 1,
        subtitles = subtitles.map { DownloadSubtitle(it.id, it.provider_id, it.language, it.label, "${it.id}.srt") })

    private inner class Watching(private val fixture: LocalSetupFixture, preferences: ProfilePreferences, downloads: List<DownloadRecord>) {
        var addons = emptyList<SubtitleCandidate>()
        var search: CompletableDeferred<Unit>? = null
        var refuses = false
        val saved = RecordedList<ProfilePreferences>()
        private var opened = 0
        private val device = object : LocalConnection by fixture.local {
            override suspend fun sources(profile: String, card: Card, publish: (SourcesOutcome) -> Unit) = SourcesOutcome(listOf(release(card))).also(publish)
            override suspend fun detail(profile: String, card: Card, offset: Int) = details(series)
            override suspend fun detailPage(profile: String, card: Card, offset: Int, limit: Int) = details(series)
            override suspend fun rankSources(profile: String, sources: List<SourceCandidate>, context: RankingContext) =
                RankedSources(sources, interimSourceGroups(sources), bestMatchFullyMatches = true)
            override suspend fun openSource(id: String) = PlaybackInput("$id-${++opened}", "file:///$id.mkv")
            override suspend fun recordProgress(input: PlaybackInput, card: Card, positionMillis: Long, durationMillis: Long?) = Unit
            override suspend fun subtitles(profile: String, card: Card): SubtitleSnapshot {
                val found = addons
                search?.await()
                return SubtitleSnapshot(Scope("", "", "", 0), found, emptyList(), complete = true)
            }
            override suspend fun updateProfilePreferences(profile: String, revision: Long, preferences: ProfilePreferences): PreferencesSnapshot {
                if (refuses) throw LocalFailure("No.")
                saved += preferences
                return PreferencesSnapshot(revision + 1, preferences)
            }
        }
        private val files = MemoryDownloadFiles().apply {
            downloads.forEach { write(it.fileName, ByteArray(10)) }
            writeBook(Json.encodeToString(DownloadBook.serializer(), DownloadBook(downloads)))
        }
        private val engine = downloads.takeIf { it.isNotEmpty() }?.let {
            DownloadEngine(files, fixture.clock.server { respond("{}") }, MutableStateFlow(DownloadNetwork.Unmetered), fixture.scope, clock = { FakeDownloads.NOW })
        }
        val controller = ApplicationController(fixture.scope, fixture.store, localFactory = { device }, downloads = engine).also {
            it.local = device
            it.capability = { DeviceCapability() }
            it.mutable.value = ApplicationState(screen = Screen.Details, selectedProfile = "one", localMode = true,
                preferences = PreferencesSnapshot(1, preferences))
        }
        val input get() = assertNotNull(controller.state.value.playback, "nothing plays: ${controller.state.value.run { "$screen, $error, $playbackFailure" }}")

        fun act(action: ApplicationController.() -> Unit) = fixture.clock.act { controller.action() }

        fun open(card: Card) {
            act {
                mutable.value = mutable.value.copy(screen = Screen.Sources, sources = listOf(release(card)), sourceTitle = card, sourceReturnScreen = Screen.Details,
                    detail = details(card.copy(identity = requireNotNull(card.parent_identity), parent_identity = null)))
                playSource(release(card))
            }
            plays(card)
        }

        fun plays(card: Card) {
            assertEquals(card.identity.id, controller.state.value.sourceTitle?.identity?.id)
            fixture.clock.act { controller.observePlaybackFor(input, PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted)) }
        }

        fun openDownload(card: Card) { act { playDownload(downloadId("one", card)) }; plays(card); assertPlaysDownload(card) }
        fun assertPlaysDownload(card: Card) = assertEquals(downloadId("one", card), input.downloadId())

        fun next(card: Card) { act { playEpisode(card) }; plays(card) }
        fun choose(card: Card) { act { choosePlayerEpisode(card) }; plays(card) }

        fun tracks(embedded: List<PlaybackTrack>, selected: Int? = null) =
            PlaybackTracks(emptyList(), (embedded + input.providerTracks(null)).map { it.copy(selected = it.id == selected) })

        fun pick(embedded: List<PlaybackTrack>, id: Int?) {
            input.reportTimingTracks(tracks(embedded, selected = if (id == null) 0 else null))
            input.viewerChoseTrack(PlaybackTrackKind.Subtitle, id)
            input.reportTimingTracks(tracks(embedded, selected = id))
        }

        fun asks(embedded: List<PlaybackTrack>): List<PlayerCommand.SelectTrack> {
            val shown = tracks(embedded)
            input.reportTimingTracks(shown)
            return input.restoredTrackCommands(shown)
        }
    }

    private fun watch(preferences: ProfilePreferences = always, downloads: List<DownloadRecord> = emptyList(), story: Watching.() -> Unit) {
        val fixture = LocalSetupFixture()
        val watching = Watching(fixture, preferences, downloads)
        try { watching.story() } finally { fixture.close(watching.controller) }
    }

    @Test fun offStaysOffOnTheNextEpisodesHoweverTheyStart() = watch {
        open(episode(1))
        assertEquals(emptyList(), asks(file))
        pick(file, null)
        next(episode(2))
        assertEquals(listOf(off), asks(file), "after Next episode")
        choose(episode(4))
        assertEquals(listOf(off), asks(file), "after an episode chosen in the player")
        next(episode(5))
        assertEquals(listOf(off), asks(file), "two episodes after the pick")
        assertEquals(emptyList(), saved, "the pick was written to the profile")
        assertEquals(always, controller.state.value.preferences?.preferences)
    }

    @Test fun aPickCarriesIntoADownloadAndOutOfItAgain() {
        val stored = harbor.copy(id = "harbor-2")
        for (choice in listOf("off", "file", "add-on")) watch(downloads = listOf(download(episode(2), listOf(stored)), download(episode(3), listOf(stored)))) {
            fun expected(candidate: SubtitleCandidate) = listOf(when (choice) { "off" -> off; "file" -> select(spanish); else -> select(input, candidate) })
            addons = listOf(harbor)
            open(episode(1))
            pick(file, when (choice) { "off" -> null; "file" -> spanish.id; else -> input.providerTrackId(harbor.id) })
            next(episode(2))
            assertPlaysDownload(episode(2))
            assertEquals(expected(stored), asks(file), "$choice in a download that plays next")
            choose(episode(3))
            assertPlaysDownload(episode(3))
            assertEquals(expected(stored), asks(file), "$choice in a download chosen in the player")
            next(episode(4))
            assertNull(input.downloadId())
            assertEquals(expected(harbor), asks(file), "$choice in the streamed episode after it")
        }
    }

    @Test fun aPickMadeInADownloadCarriesOn() = watch(downloads = listOf(download(episode(1), emptyList()))) {
        openDownload(episode(1))
        pick(file, null)
        next(episode(2))
        assertEquals(listOf(off), asks(file))
    }

    @Test fun aLanguageIsFoundAgainByWhatItIsAndNotByItsPlaceInTheFile() = watch {
        open(episode(1))
        pick(file, spanish.id)
        next(episode(2))
        val reordered = listOf(signs.copy(id = 0), PlaybackTrack(1, "French", false, "fr"), english.copy(id = 2), spanish.copy(id = 3, label = "Castellano · Spanish", language = "spa"))
        assertEquals(listOf(select(reordered.last())), asks(reordered))
    }

    @Test fun signsOnlyStaysSignsOnly() = watch {
        open(episode(1))
        pick(file, signs.id)
        next(episode(2))
        assertEquals(listOf(select(signs.copy(id = 7))), asks(listOf(english, spanish, signs.copy(id = 7))))
        next(episode(3))
        assertEquals(emptyList(), asks(listOf(english, spanish)), "full dialogue is not what was picked")
    }

    @Test fun theSameOriginAndReleaseComeFirst() = watch {
        addons = listOf(orbit, harbor)
        open(episode(1))
        pick(file, input.providerTrackId(harbor.id))
        addons = listOf(orbit.copy(id = "orbit-2"), harbor.copy(id = "harbor-2"))
        next(episode(2))
        assertEquals(listOf(select(input, addons[1])), asks(file), "the add-on it was picked from")
        val named = listOf(spanish, spanish.copy(id = 5, label = "Latin release · Spanish", name = "Latin release"))
        pick(named, 5)
        next(episode(3))
        assertEquals(listOf(select(named[1])), asks(named), "the release it was picked from")
        next(episode(4))
        assertEquals(listOf(select(spanish)), asks(file), "the file's own track before an add-on's")
    }

    @Test fun anotherOriginServesWhenThePickedOneHasNothing() = watch {
        addons = listOf(harbor)
        open(episode(1))
        pick(file, input.providerTrackId(harbor.id))
        addons = listOf(orbit)
        next(episode(2))
        assertEquals(listOf(select(input, orbit)), asks(listOf(english)))
        addons = emptyList()
        next(episode(3))
        assertEquals(listOf(select(spanish)), asks(file))
    }

    @Test fun theFilesOwnTrackShowsUntilThePickedAddOnAnswers() = watch {
        addons = listOf(harbor)
        open(episode(1))
        pick(file, input.providerTrackId(harbor.id))
        val searching = CompletableDeferred<Unit>().also { search = it }
        next(episode(2))
        assertEquals(listOf(select(spanish)), asks(file))
        assertEquals(emptyList(), asks(file), "the same track is asked for once")
        act { searching.complete(Unit) }
        assertEquals(listOf(select(input, harbor)), asks(file))
        assertEquals(emptyList(), asks(file))
    }

    @Test fun withoutAMatchTheProfileDecidesAndTheEpisodeAfterThatLooksAgain() = watch {
        open(episode(1))
        pick(file, spanish.id)
        addons = listOf(SubtitleCandidate("english", "addon:harbor", "en", "English · Harbor"))
        next(episode(2))
        assertEquals(emptyList(), asks(listOf(english)))
        assertEquals("english", preferredProviderSubtitle(input, input.providerSubtitles.value)?.id, "the profile's rule does not decide")
        next(episode(3))
        assertEquals(listOf(select(spanish)), asks(file))
    }

    @Test fun noOtherSubtitleShowsWhileThePickIsLookedFor() = watch {
        open(episode(1))
        pick(file, spanish.id)
        val profiles = SubtitleCandidate("english", "addon:harbor", "en", "English · Harbor")
        addons = listOf(profiles)
        val searching = CompletableDeferred<Unit>().also { search = it }
        next(episode(2))
        assertEquals(emptyList(), asks(listOf(english)))
        assertNull(preferredProviderSubtitle(input, listOf(profiles)), "the profile's language flashed up before the pick was looked for")
        act { searching.complete(Unit) }
        assertEquals(emptyList(), asks(listOf(english)))
        assertEquals(profiles, preferredProviderSubtitle(input, input.providerSubtitles.value))
    }

    @Test fun aNewPickReplacesTheOldOne() = watch {
        open(episode(1))
        pick(file, null)
        next(episode(2))
        asks(file)
        pick(file, english.id)
        next(episode(3))
        assertEquals(listOf(select(english)), asks(file))
    }

    @Test fun aChangedSubtitleSettingReplacesThePick() {
        for (change in listOf<(ProfilePreferences) -> ProfilePreferences>({ it.withSubtitleMode("foreign") }, { it.copy(preferred_subtitle_language = "fr") })) watch {
            open(episode(1))
            pick(file, null)
            act { savePlaybackPreferences(change(always)) }
            assertEquals(listOf(change(always)), saved)
            act { savePlaybackPreferences(always) }
            next(episode(2))
            assertEquals(emptyList(), asks(file), "a pick from before the change came back")
            pick(file, null)
            next(episode(3))
            assertEquals(listOf(off), asks(file), "a pick after the change")
        }
    }

    @Test fun aRefusedSettingOrAnotherSettingLeavesThePick() = watch {
        open(episode(1))
        pick(file, null)
        act { savePlaybackPreferences(always.copy(subtitle_font_scale = 1.5)) }
        refuses = true
        act { savePlaybackPreferences(always.copy(subtitle_font_scale = 1.5).withSubtitleMode("foreign")) }
        assertEquals("always", controller.state.value.preferences?.preferences?.subtitleMode)
        next(episode(2))
        assertEquals(listOf(off), asks(file))
    }

    @Test fun anotherTitleStartsFromTheProfileAndSoDoesComingBack() = watch {
        open(episode(1))
        pick(file, null)
        open(episode(1, other))
        assertEquals(emptyList(), asks(file))
        open(episode(2))
        assertEquals(emptyList(), asks(file))
    }

    @Test fun anotherProfileStartsFromItsOwnRule() = watch {
        open(episode(1))
        pick(file, null)
        act { mutable.value = mutable.value.copy(selectedProfile = "two") }
        open(episode(2))
        assertEquals(emptyList(), asks(file))
    }

    @Test fun aClosedPlayerForgetsThePick() = watch {
        open(episode(1))
        pick(file, null)
        act { closePlayer() }
        open(episode(2))
        assertEquals(emptyList(), asks(file))
        pick(file, null)
        act { navigate(Screen.Home) }
        open(episode(3))
        assertEquals(emptyList(), asks(file), "after leaving for another page")
    }

    @Test fun choosingTheNextEpisodesSourceKeepsThePickAndLeavingThatListEndsIt() = watch(always.copy(source_selection = "ask", remembered_source_reuse = false)) {
        open(episode(1))
        pick(file, null)
        act { playEpisode(episode(2)) }
        assertEquals(Screen.Sources, controller.state.value.screen)
        act { playSource(assertNotNull(state.value.sources.firstOrNull())) }
        plays(episode(2))
        assertEquals(listOf(off), asks(file))
        act { playEpisode(episode(3)) }
        assertEquals(Screen.Sources, controller.state.value.screen)
        act { backSources() }
        open(episode(3))
        assertEquals(emptyList(), asks(file))
    }

    @Test fun aPickThePlayerCouldNotShowIsNotCarried() = watch {
        open(episode(1))
        pick(file, null)
        next(episode(2))
        asks(file)
        input.viewerChoseTrack(PlaybackTrackKind.Subtitle, spanish.id)
        input.controlFailed(PlaybackControl.Track, "refused") {}
        next(episode(3))
        assertEquals(listOf(off), asks(file))
    }

    @Test fun anotherSourceOfTheSameEpisodeKeepsThePick() = watch {
        open(episode(1))
        pick(file, spanish.id)
        act { playSource(requireNotNull(state.value.playingSource)) }
        assertEquals(listOf(select(spanish.copy(id = 4))), asks(listOf(english, spanish.copy(id = 4))))
    }
}
