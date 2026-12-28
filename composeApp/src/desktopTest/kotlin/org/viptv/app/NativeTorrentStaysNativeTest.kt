package org.viptv.app

import kotlinx.serialization.json.jsonPrimitive
import org.junit.runner.RunWith
import org.viptv.app.NativeTorrentApp.Companion.FAILURE
import org.viptv.app.NativeTorrentApp.Companion.LATER
import org.viptv.app.NativeTorrentApp.Companion.SAVED
import org.viptv.app.NativeTorrentApp.Companion.direct
import org.viptv.app.NativeTorrentApp.Companion.otherTorrent
import org.viptv.app.NativeTorrentApp.Companion.torrent
import org.viptv.app.NativeTorrentApp.Open
import org.viptv.app.NativeTorrentApp.Runtime
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.connection.DeviceCapability
import org.viptv.app.connection.NATIVE_TORRENT_FAILURE
import org.viptv.app.connection.NativeTorrentFailure
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTrackKind
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.player.PlayerCommand
import org.viptv.app.state.*
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@RunWith(CaseRunner::class)
class NativeTorrentStaysNativeTest {
    enum class Failing { Opening, BeforeTheFirstFrame, AfterTheFirstFrame }
    private val failing = Failing.entries

    private fun NativeTorrentApp.failsWhile(moment: Failing) {
        if (moment == Failing.Opening) runtime = Runtime.Fails
        val input = open()
        if (moment == Failing.Opening) return
        assertTrue(assertNotNull(input).localTorrent)
        if (moment == Failing.AfterTheFirstFrame) shows(input, LATER)
        fails(input)
    }

    private fun NativeTorrentApp.assertItsOwnFailure(source: String = torrent.id) {
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertEquals(Screen.Player, state.screen)
        assertEquals(source, state.playingSource?.id)
        assertNull(state.error)
        assertNull(state.openingSource)
    }

    private fun NativeTorrentApp.assertWaitsForTheViewer(source: String = torrent.id) {
        val admitted = opens.snapshot()
        val acquired = acquisitions
        assertItsOwnFailure(source)
        assertNull(state.fallbackNotice)
        assertNull(state.bestMatch)
        clock.pass(2.minutes)
        assertItsOwnFailure(source)
        assertNull(state.fallbackNotice)
        assertEquals(admitted, opens.snapshot())
        assertEquals(acquired, acquisitions)
    }

    private fun NativeTorrentApp.assertOnlyThisDevice() =
        assertEquals(emptyList(), opens.snapshot().filter { it.delivery == "gateway" })

    data class FailingOn(val moment: Failing, val platform: ClientPlatform) { override fun toString() = "$moment on $platform" }
    private val failingEverywhere = listOf(ClientPlatform.AndroidPhone, ClientPlatform.AndroidTv).flatMap { platform -> failing.map { FailingOn(it, platform) } }

    @Test @Each("failingEverywhere") fun aFailedTorrentShowsItsOwnFailureAndOpensNothingElse(case: FailingOn) = NativeTorrentApp(case.platform).use { device ->
        val opening = case.moment == Failing.Opening
        device.failsWhile(case.moment)
        device.assertItsOwnFailure()
        device.clock.pass(2.minutes)
        device.assertItsOwnFailure()
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
        assertEquals(1, device.acquisitions)
        val report = device.reports.snapshot().single()
        assertEquals(if (opening) "open_failed" else "renderer", report.getValue("cause").jsonPrimitive.content)
        if (!opening) return@use
        assertEquals(FAILURE, device.state.openFailure?.message)
        assertEquals(NATIVE_TORRENT_FAILURE, report.getValue("operation").jsonPrimitive.content)
        assertEquals("worker_open:TimeoutException", report.getValue("detail").jsonPrimitive.content)
        assertEquals(listOf("lease-1"), device.closed.snapshot())
    }

    enum class Silent { Server, Runtime }
    data class NoAnswer(val from: Silent, val bestMatch: Boolean) { override fun toString() = "$from${if (bestMatch) " under Best match" else ""}" }
    private val noAnswer = Silent.entries.flatMap { listOf(NoAnswer(it, bestMatch = false), NoAnswer(it, bestMatch = true)) }

    @Test @Each("noAnswer") fun aTorrentNobodyAnswersForEndsInTheFailure(case: NoAnswer) = NativeTorrentApp().use { device ->
        if (case.from == Silent.Server) device.serverAnswers = false else device.runtime = Runtime.Hangs
        if (case.bestMatch) device.startsBestMatch() else device.open()
        device.clock.pass(151.seconds)
        device.assertWaitsForTheViewer()
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
    }

    @Test @Each("failing") fun aTorrentOnALiveChannelIsNotRecoveredThroughTheGateway(moment: Failing) = NativeTorrentApp().use { device ->
        device.app.livePlaybackChannel = "news"
        device.failsWhile(moment)
        device.clock.pass(1.minutes)
        device.assertItsOwnFailure()
        assertFalse(device.state.liveReconnecting)
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
    }

    enum class Asked(val placeMillis: Long) { WhereItWasLeft(SAVED), FromTheBeginning(0), AtAPlace(LATER) }
    data class FailedAfter(val asked: Asked, val opened: Boolean) { override fun toString() = "$asked, ${if (opened) "opened" else "not opened"}" }
    private val asked = Asked.entries.flatMap { listOf(FailedAfter(it, opened = false), FailedAfter(it, opened = true)) }

    private fun NativeTorrentApp.failsAfter(case: FailedAfter) {
        if (!case.opened) runtime = Runtime.Fails
        clock.act {
            when (case.asked) {
                Asked.WhereItWasLeft -> app.playSource(torrent)
                Asked.FromTheBeginning -> { app.updateState { it.copy(sourcesStartOver = true) }; app.playSource(torrent) }
                Asked.AtAPlace -> app.openSource(torrent, forceGateway = false, positionMillis = LATER)
            }
        }
        if (case.opened) fails(playing())
    }

    @Test @Each("asked") fun retryStartsTheSameTorrentWhereItWasAskedFor(case: FailedAfter) = NativeTorrentApp().use { device ->
        device.failsAfter(case)
        repeat(2) {
            device.runtime = Runtime.Fails
            device.retry()
            device.assertItsOwnFailure()
        }
        device.runtime = Runtime.Works
        device.retry()
        val again = device.playing()
        assertTrue(again.localTorrent)
        assertEquals(case.asked.placeMillis, again.positionMillis)
        assertNull(device.state.playbackFailure)
        assertNull(device.state.openFailure)
        assertEquals(4, device.opens.size)
        assertTrue(device.opens.snapshot().all { it.source == torrent.id && it.delivery == "native_torrent" })
    }

    @Test fun retryKeepsASkipMadeBeforeTheFirstPicture() = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.place.sought(LATER, chosen = true)
        device.fails(input)
        device.retry()
        assertEquals(LATER, device.playing().positionMillis)
        device.assertOnlyThisDevice()
    }

    private val main = PlaybackTrack(1, "English", selected = true, language = "en", name = "Main")
    private val commentary = PlaybackTrack(2, "English", selected = false, language = "en", name = "Commentary")
    private val captions = PlaybackTrack(5, "English", selected = false, language = "en", name = "Captions")

    @Test @Each("paused") fun retryKeepsThePlaceThePauseAndTheTracks(paused: Boolean) = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.reportTimingTracks(PlaybackTracks(audio = listOf(main.copy(selected = false), commentary.copy(selected = true)),
            subtitles = listOf(captions.copy(selected = true))))
        device.shows(input, LATER)
        if (paused) device.clock.act { device.app.setPlaybackPaused(true) }
        device.fails(input)
        device.runtime = Runtime.Fails
        device.retry()
        device.assertItsOwnFailure()
        device.runtime = Runtime.Works
        device.retry()
        val again = device.playing()
        assertEquals(LATER, again.positionMillis)
        assertEquals(paused, device.state.paused)
        assertEquals(listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, commentary.id), PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, captions.id)),
            again.restoredTrackCommands(PlaybackTracks(audio = listOf(main, commentary), subtitles = listOf(captions))))
        device.assertOnlyThisDevice()
    }
    private val paused = listOf(false, true)

    private val offered = PlaybackTracks(audio = listOf(main, commentary), subtitles = listOf(captions))
    private val picked = listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, commentary.id), PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, captions.id))

    private fun PlaybackInput.picks(confirmed: Boolean) {
        reportTimingTracks(offered)
        viewerChoseTrack(PlaybackTrackKind.Audio, commentary.id)
        if (confirmed) reportTimingTracks(offered.copy(audio = listOf(main.copy(selected = false), commentary.copy(selected = true))))
        viewerChoseTrack(PlaybackTrackKind.Subtitle, captions.id)
        if (confirmed) reportTimingTracks(PlaybackTracks(listOf(main.copy(selected = false), commentary.copy(selected = true)), listOf(captions.copy(selected = true))))
    }
    private val confirmed = listOf(true, false)

    @Test @Each("confirmed") fun retryKeepsTheTracksPickedBeforeTheFirstPicture(confirmed: Boolean) = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.picks(confirmed)
        device.fails(input)
        device.runtime = Runtime.Fails
        device.retry()
        device.assertItsOwnFailure()
        device.runtime = Runtime.Works
        device.retry()
        assertEquals(picked, device.playing().restoredTrackCommands(offered))
        device.assertOnlyThisDevice()
    }

    @Test fun retryKeepsThePickedTracksWhenItAlsoShowsNothing() = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.picks(confirmed = true)
        device.fails(input)
        device.retry()
        device.fails(device.playing())
        device.retry()
        val restarted = device.playing()
        restarted.reportTimingTracks(offered)
        assertEquals(picked, restarted.restoredTrackCommands(offered))
        device.fails(restarted)
        device.retry()
        assertEquals(picked, device.playing().restoredTrackCommands(offered))
    }

    @Test fun retryKeepsSubtitlesTurnedOffBeforeTheFirstPicture() = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.reportTimingTracks(offered.copy(subtitles = listOf(captions.copy(selected = true))))
        input.viewerChoseTrack(PlaybackTrackKind.Subtitle, null)
        device.fails(input)
        device.retry()
        assertEquals(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, null), device.playing().restoredTrackCommands(offered).last())
    }

    @Test fun retryLeavesSubtitlesNobodyPickedToTheProfile() = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.reportTimingTracks(offered)
        device.fails(input)
        device.retry()
        val again = device.playing()
        assertFalse(again.suppressAutomaticProvider)
        assertEquals(input.automaticSubtitles.value, again.automaticSubtitles.value)
        assertTrue(again.restoredTrackCommands(offered).none { it.kind == PlaybackTrackKind.Subtitle })
    }

    @Test fun retryForgetsATrackThePlayerRefused() = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        input.reportTimingTracks(offered)
        input.viewerChoseTrack(PlaybackTrackKind.Audio, commentary.id)
        input.viewerTrackChoiceRefused()
        device.fails(input)
        device.retry()
        assertEquals(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, main.id), device.playing().restoredTrackCommands(offered).first())
    }

    @Test @Each("failing") fun retryNeedsNoGatewayOnTheAccount(moment: Failing) = NativeTorrentApp(accountHasGateway = false).use { device ->
        device.failsWhile(moment)
        device.assertItsOwnFailure()
        device.runtime = Runtime.Works
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(List(2) { "native_torrent" }, device.opens.snapshot().map { it.delivery })
    }

    @Test @Each("failing") fun aRetryTheServerCannotNegotiateIsNotHandedToTheGateway(moment: Failing) = NativeTorrentApp().use { device ->
        device.failsWhile(moment)
        val place = if (moment == Failing.AfterTheFirstFrame) LATER else SAVED
        device.negotiates = false
        device.retry()
        device.assertItsOwnFailure()
        assertEquals(FAILURE, device.state.openFailure?.message)
        assertEquals(1, device.opens.size)
        device.negotiates = true
        device.runtime = Runtime.Works
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(place, device.playing().positionMillis)
        device.assertOnlyThisDevice()
    }

    @Test @Each("failing") fun aRetryTheServerAnswersWithTheGatewayIsNotPlayed(moment: Failing) = NativeTorrentApp().use { device ->
        device.failsWhile(moment)
        device.serverPicksNative = false
        device.retry()
        device.assertItsOwnFailure()
        assertNull(device.state.playback)
        assertEquals("lease-2", device.closed.snapshot().last())
        device.clock.pass(2.minutes)
        assertEquals(2, device.opens.size)
        device.serverPicksNative = true
        device.runtime = Runtime.Works
        device.retry()
        assertTrue(device.playing().localTorrent)
    }

    @Test fun theAppsOwnOpenerReopensATorrentOnThisDeviceOnly() = NativeTorrentApp().use { device ->
        val opener = ApplicationController(device.clock.scope, device.store).apply { capability = { DeviceCapability() } }.leaseOpener
        val refused = device.clock.act {
            runCatching { opener.reopenNative(assertNotNull(device.app.connection), torrent, "profile", null) { } }.exceptionOrNull()
        }
        assertIs<NativeTorrentFailure>(refused, "$refused")
        assertEquals(0, device.opens.size)
    }

    private val androids = listOf(ClientPlatform.AndroidPhone, ClientPlatform.AndroidTv)

    @Test @Each("androids") fun aTorrentTheServerCannotNegotiateIsUnsupportedInsteadOfHandedToTheGateway(platform: ClientPlatform) = NativeTorrentApp(platform).use { device ->
        device.negotiates = false
        device.open()
        assertEquals(FAILURE, device.state.openFailure?.message)
        device.assertWaitsForTheViewer()
        assertEquals(0, device.opens.size)
        device.negotiates = true
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
    }

    @Test @Each("androids") fun aTorrentTheServerSendsThroughTheGatewayIsNotPlayed(platform: ClientPlatform) = NativeTorrentApp(platform).use { device ->
        device.serverPicksNative = false
        device.open()
        device.assertWaitsForTheViewer()
        assertEquals(1, device.opens.size)
        assertEquals(listOf("lease-1"), device.closed.snapshot())
    }

    @Test @Each("notAdmitted") fun aLiveTorrentThatWasNeverAdmittedIsNotRecoveredThroughTheGateway(reason: NotAdmitted) = NativeTorrentApp().use { device ->
        device.app.livePlaybackChannel = "news"
        device.neverAdmits(reason)
        device.open()
        device.assertWaitsForTheViewer()
        assertFalse(device.state.liveReconnecting)
        assertEquals(0, device.opens.size)
    }

    @Test fun aTorrentWhoseSourceIsGoneOnceItWasAdmittedIsNotOpenedAgain() = NativeTorrentApp().use { device ->
        device.runtime = Runtime.Fails
        device.runtimeFailure = RemoteFailure(404, "This source is no longer available.", code = "source_not_found")
        device.foundAgain = listOf(torrent.copy(id = "sintel-again"))
        device.open()
        device.assertWaitsForTheViewer()
        assertEquals(1, device.opens.size)
    }

    @Test fun aTorrentTheSourceListDidNotLabelIsRetriedOnThisDevice() = NativeTorrentApp().use { device ->
        val unlabelled = torrent.copy(delivery = null)
        device.app.updateState { it.withSourceList(NativeTorrentApp.film, rows = listOf(unlabelled, direct), complete = true) }
        device.runtime = Runtime.Fails
        device.open(unlabelled)
        device.negotiates = false
        device.retry()
        device.assertWaitsForTheViewer()
        assertEquals(1, device.opens.size)
    }

    enum class Ended { WhileOpening, WhileItWasReleased, WhilePlaying, AfterFailingToOpen, AfterFailing, AfterARetry }
    private val ended = Ended.entries

    private fun NativeTorrentApp.ends(ended: Ended) {
        when (ended) {
            Ended.WhileOpening -> { runtime = Runtime.Hangs; open() }
            Ended.WhileItWasReleased -> { runtime = Runtime.Fails; releaseTakes = 2.seconds; open() }
            Ended.WhilePlaying -> shows(assertNotNull(open()), LATER)
            Ended.AfterFailingToOpen -> failsWhile(Failing.Opening)
            Ended.AfterFailing -> failsWhile(Failing.AfterTheFirstFrame)
            Ended.AfterARetry -> { failsWhile(Failing.BeforeTheFirstFrame); retry() }
        }
        leave()
        clock.pass(10.seconds)
    }

    @Test @Each("ended") fun closingLeavesNothingOfTheTorrentBehind(ended: Ended) = NativeTorrentApp().use { device ->
        device.ends(ended)
        assertEquals(Screen.Sources, device.state.screen)
        assertNull(device.state.playbackFailure)
        assertNull(device.state.openFailure)
        assertNull(device.app.declaredFailure)
        assertNull(device.app.remotePlayback)
        assertEquals(List(device.opens.size) { "lease-${it + 1}" }, device.closed.snapshot())
    }

    @Test @Each("ended") fun aLaterStartOfTheSameTorrentStartsAfresh(ended: Ended) = NativeTorrentApp().use { device ->
        device.ends(ended)
        device.runtime = Runtime.Works
        assertTrue(assertNotNull(device.open()).localTorrent)
        assertEquals(Open(torrent.id, "native_torrent", null), device.opens.snapshot().last())
        assertEquals(SAVED, device.playing().positionMillis)
        assertFalse(device.state.paused)
        assertNull(device.state.playbackFailure)
    }

    @Test @Each("ended") fun aLaterStartTheServerCannotNegotiateIsNotHandedToTheGateway(ended: Ended) = NativeTorrentApp().use { device ->
        device.ends(ended)
        device.negotiates = false
        device.open()
        device.assertWaitsForTheViewer()
        device.assertOnlyThisDevice()
    }

    @Test fun aTorrentPickedAgainAfterAnotherSourcePlayedStartsOnThisDevice() = NativeTorrentApp().use { device ->
        device.failsWhile(Failing.Opening)
        device.clock.act { device.app.chooseAnotherSource(); device.app.pickPlayerSource(direct) }
        device.shows(device.playing(), LATER)
        device.runtime = Runtime.Works
        device.clock.act { device.app.chooseAnotherSource(); device.app.pickPlayerSource(torrent) }
        assertTrue(device.playing().localTorrent)
        assertEquals(LATER, device.playing().positionMillis)
        assertEquals(listOf("native_torrent", "direct", "native_torrent"), device.opens.snapshot().map { it.delivery })
    }

    @Test @Each("failing") fun theFailedTorrentPickedAgainFromItsFailureStaysOnThisDevice(moment: Failing) = NativeTorrentApp().use { device ->
        device.failsWhile(moment)
        device.negotiates = false
        device.clock.act { device.app.chooseAnotherSource(); device.app.pickPlayerSource(torrent) }
        device.assertItsOwnFailure()
        assertEquals(1, device.opens.size)
    }

    private fun NativeTorrentApp.startsBestMatch() = clock.act {
        val rows = listOf(torrent, otherTorrent, direct)
        app.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), torrent)
    }

    @Test @Each("failing") fun bestMatchStaysWithATorrentThatWasAdmitted(moment: Failing) = NativeTorrentApp().use { device ->
        if (moment == Failing.Opening) device.runtime = Runtime.Fails
        device.startsBestMatch()
        if (moment == Failing.AfterTheFirstFrame) device.shows(device.playing(), LATER)
        if (moment != Failing.Opening) device.fails(device.playing())
        device.assertWaitsForTheViewer()
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
        assertEquals(1, device.acquisitions)
        assertEquals(1, device.reports.size)
        device.runtime = Runtime.Works
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(listOf(torrent.id, torrent.id), device.opens.snapshot().map { it.source })
        assertEquals(2, device.acquisitions)
    }

    enum class NotAdmitted { NotNegotiated, Refused }
    private val notAdmitted = NotAdmitted.entries

    private fun NativeTorrentApp.neverAdmits(reason: NotAdmitted) {
        if (reason == NotAdmitted.NotNegotiated) negotiates = false else refusesTorrents = true
    }

    @Test @Each("notAdmitted") fun bestMatchMovesOnFromATorrentThatWasNeverAdmitted(reason: NotAdmitted) = NativeTorrentApp().use { device ->
        device.neverAdmits(reason)
        device.startsBestMatch()
        assertEquals(otherTorrent.id, device.state.fallbackNotice?.next?.id)
        device.clock.until("the direct source") { device.state.playback != null }
        assertEquals(listOf(Open(direct.id, "direct", null)), device.opens.snapshot())
        assertEquals(if (reason == NotAdmitted.NotNegotiated) emptyList() else listOf(Open(torrent.id, "native_torrent", null), Open(otherTorrent.id, "native_torrent", null)),
            device.refused.snapshot())
        assertEquals(0, device.acquisitions)
    }

    @Test @Each("notAdmitted") fun stoppingBestMatchLeavesTheTorrentsOwnFailureToRetry(reason: NotAdmitted) = NativeTorrentApp().use { device ->
        device.neverAdmits(reason)
        device.startsBestMatch()
        device.clock.act { device.app.stopBestMatchFallback() }
        device.assertWaitsForTheViewer()
        assertEquals(0, device.opens.size)
        device.negotiates = true
        device.refusesTorrents = false
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
    }

    data class Losing(val shown: Boolean, val paused: Boolean, val bestMatch: Boolean) {
        override fun toString() = listOf(if (shown) "shown" else "not shown", if (paused) "paused" else "playing", if (bestMatch) "Best match" else "picked").joinToString()
    }
    private val losing = listOf(false, true).flatMap { shown -> listOf(false, true).flatMap { paused -> listOf(false, true).map { Losing(shown, paused, it) } } }

    @Test @Each("losing") fun aTorrentThatLostItsLeaseWaitsForRetry(case: Losing) = NativeTorrentApp().use { device ->
        if (case.bestMatch) device.startsBestMatch() else device.open()
        val lost = device.playing()
        lost.picks(confirmed = true)
        if (case.shown) device.shows(lost, LATER)
        if (case.paused) device.clock.act { device.app.setPlaybackPaused(true) }
        val place = if (case.shown) LATER else SAVED
        device.leaseFailure = RemoteFailure(410, "This playback has ended.")
        device.clock.until("the lost lease", timeout = 30.seconds) { device.state.playbackFailure != null }
        device.assertWaitsForTheViewer()
        assertNull(device.state.playback)
        assertEquals(place, device.state.openFailure?.positionMillis)
        assertEquals(listOf("lease-1"), device.closed.snapshot())
        assertEquals(1, device.opens.size)
        assertEquals(1, device.acquisitions)
        device.leaseFailure = null
        device.retry()
        val again = device.playing()
        assertTrue(again.localTorrent)
        assertEquals(listOf(torrent.id, torrent.id), device.opens.snapshot().map { it.source })
        assertEquals(2, device.acquisitions)
        assertEquals(place, again.positionMillis)
        assertEquals(case.paused, device.state.paused)
        assertEquals(picked, again.restoredTrackCommands(offered))
        device.assertOnlyThisDevice()
    }

    private fun NativeTorrentApp.losesItsLease(vararg found: SourceCandidate) {
        shows(assertNotNull(open()), LATER)
        foundAgain = found.toList()
        gone = setOf(torrent.id)
        leaseFailure = RemoteFailure(404, "This playback is unavailable.", code = "playback_not_found")
        clock.until("the lost lease", timeout = 30.seconds) { state.playbackFailure != null }
        assertWaitsForTheViewer()
        assertEquals(1, opens.size)
        leaseFailure = null
    }

    @Test fun aLostTorrentIsFoundAgainOnRetryAndNotHandedToTheGateway() = NativeTorrentApp().use { device ->
        val again = torrent.copy(id = "sintel-again")
        device.losesItsLease(again)
        device.negotiates = false
        device.retry()
        device.assertWaitsForTheViewer()
        assertEquals(1, device.opens.size)
        device.negotiates = true
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(Open(again.id, "native_torrent", LATER), device.opens.snapshot().last())
        assertEquals(2, device.opens.size)
    }

    @Test fun aLostTorrentIsNotReplacedByAnotherRelease() = NativeTorrentApp().use { device ->
        device.losesItsLease(torrent.copy(id = "sintel-remux", label = "Sintel 2160p", source_fingerprint = "another-file"))
        device.retry()
        device.assertWaitsForTheViewer()
        assertEquals(1, device.opens.size)
    }

    private val stillLeased = listOf(true, false)

    @Test @Each("stillLeased") fun goingBackToATorrentAfterAnEpisodeThatShowedNothingAdmitsNothing(stillLeased: Boolean) = NativeTorrentApp().use { device ->
        val (first, second) = NativeTorrentApp.episodes
        device.app.updateState { it.copy(sourceTitle = first, detail = NativeTorrentApp.seasonDetail)
            .withSourceList(first, rows = listOf(torrent), complete = true) }
        val left = assertNotNull(device.open())
        left.picks(confirmed = true)
        device.shows(left, LATER)
        device.clock.act { device.app.setPlaybackPaused(true) }
        device.foundAgain = listOf(otherTorrent)
        device.clock.act { device.app.choosePlayerEpisode(second) }
        val next = device.playing()
        assertEquals(otherTorrent.id, device.state.playingSource?.id)
        if (!stillLeased) device.leaseFailure = RemoteFailure(410, "This playback has ended.")
        device.fails(next)
        assertEquals(first, device.state.sourceTitle)
        assertEquals(2, device.opens.size)
        if (stillLeased) {
            assertEquals("lease-1", device.playing().id)
            assertTrue(device.state.paused)
            assertEquals(2, device.acquisitions)
            return@use
        }
        device.assertWaitsForTheViewer()
        assertEquals(2, device.acquisitions)
        assertEquals(setOf("lease-1", "lease-2"), device.closed.snapshot().toSet())
        device.leaseFailure = null
        device.retry()
        val again = device.playing()
        assertTrue(again.localTorrent)
        assertEquals(LATER, again.positionMillis)
        assertEquals(picked, again.restoredTrackCommands(offered))
        assertTrue(device.state.paused)
        assertEquals(3, device.opens.size)
        device.assertOnlyThisDevice()
    }

    @Test @Each("asked") fun anotherSourceStartsWhereTheFailedTorrentWasAskedFor(case: FailedAfter) = NativeTorrentApp().use { device ->
        device.failsAfter(case)
        device.clock.act { device.app.chooseAnotherSource() }
        assertTrue(device.state.playerSources)
        assertEquals(torrent.id, device.state.playingSource?.id)
        device.clock.act { device.app.pickPlayerSource(direct) }
        assertEquals(case.asked.placeMillis, device.playing().positionMillis)
        assertEquals(listOf(torrent.id to "native_torrent", direct.id to "direct"), device.opens.snapshot().map { it.source to it.delivery })
    }

    @Test fun anotherSourceContinuesPausedFromTheFailedTorrentsPlace() = NativeTorrentApp().use { device ->
        val input = assertNotNull(device.open())
        device.shows(input, LATER)
        device.clock.act { device.app.setPlaybackPaused(true) }
        device.fails(input)
        device.clock.act { device.app.chooseAnotherSource(); device.app.pickPlayerSource(direct) }
        assertEquals(LATER, device.playing().positionMillis)
        assertTrue(device.state.paused)
    }

    @Test fun backReturnsToTheSourceListTheTorrentWasPickedFrom() = NativeTorrentApp().use { device ->
        device.runtime = Runtime.Fails
        device.open()
        device.leave()
        assertEquals(Screen.Sources, device.state.screen)
        assertTrue(torrent.id in device.state.sources.map { it.id })
        assertEquals(torrent.id, device.state.playingSource?.id)
        assertNull(device.state.playbackFailure)
        assertEquals(1, device.opens.size)
    }
}
