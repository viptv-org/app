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
import org.viptv.app.connection.NATIVE_TORRENT_FAILURE
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.player.PlaybackFailure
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

    private fun NativeTorrentApp.assertOnlyThisDevice() =
        assertEquals(emptyList(), opens.snapshot().filter { it.delivery == "gateway" })

    @Test @Each("failing") fun aFailedTorrentShowsItsOwnFailureAndOpensNothingElse(moment: Failing) {
        for (platform in listOf(ClientPlatform.AndroidPhone, ClientPlatform.AndroidTv)) NativeTorrentApp(platform).use { device ->
            device.failsWhile(moment)
            device.assertItsOwnFailure()
            device.clock.pass(2.minutes)
            device.assertItsOwnFailure()
            assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot(), "$platform")
            assertEquals(1, device.acquisitions, "$platform")
            val report = device.reports.snapshot().single()
            assertEquals(if (moment == Failing.Opening) "open_failed" else "renderer", report.getValue("cause").jsonPrimitive.content)
            if (moment == Failing.Opening) {
                assertEquals(FAILURE, device.state.openFailure?.message)
                assertEquals(NATIVE_TORRENT_FAILURE, report.getValue("operation").jsonPrimitive.content)
                assertEquals("worker_open:TimeoutException", report.getValue("detail").jsonPrimitive.content)
                assertEquals(listOf("lease-1"), device.closed.snapshot())
            }
        }
    }

    @Test fun aRuntimeThatNeverAnswersEndsInTheFailure() = NativeTorrentApp().use { device ->
        device.runtime = Runtime.Hangs
        device.open()
        device.clock.pass(151.seconds)
        device.assertItsOwnFailure()
        assertEquals(1, device.opens.size)
        device.assertOnlyThisDevice()
    }

    @Test fun aTorrentOnALiveChannelIsNotRecoveredThroughTheGateway() = NativeTorrentApp().use { device ->
        device.app.livePlaybackChannel = "news"
        device.runtime = Runtime.Fails
        device.open()
        device.assertItsOwnFailure()
        assertFalse(device.state.liveReconnecting)
        assertEquals(listOf(Open(torrent.id, "native_torrent", null)), device.opens.snapshot())
    }

    enum class Asked(val placeMillis: Long) { WhereItWasLeft(SAVED), FromTheBeginning(0), AtAPlace(LATER) }
    private val asked = Asked.entries

    private fun NativeTorrentApp.asksFor(asked: Asked) = clock.act {
        when (asked) {
            Asked.WhereItWasLeft -> app.playSource(torrent)
            Asked.FromTheBeginning -> { app.updateState { it.copy(sourcesStartOver = true) }; app.playSource(torrent) }
            Asked.AtAPlace -> app.openSource(torrent, forceGateway = false, positionMillis = LATER)
        }
    }

    @Test @Each("asked") fun retryStartsTheSameTorrentWhereItWasAskedFor(asked: Asked) {
        for (opened in listOf(false, true)) NativeTorrentApp().use { device ->
            if (!opened) device.runtime = Runtime.Fails
            device.asksFor(asked)
            if (opened) device.fails(device.playing())
            repeat(2) {
                device.runtime = Runtime.Fails
                device.retry()
                device.assertItsOwnFailure()
            }
            device.runtime = Runtime.Works
            device.retry()
            val again = device.playing()
            assertTrue(again.localTorrent)
            assertEquals(asked.placeMillis, again.positionMillis, "opened: $opened")
            assertNull(device.state.playbackFailure)
            assertNull(device.state.openFailure)
            assertEquals(4, device.opens.size)
            assertTrue(device.opens.snapshot().all { it.source == torrent.id && it.delivery == "native_torrent" })
        }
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

    @Test fun aServerWithoutNativeTorrentsStillStartsThemItself() = NativeTorrentApp().use { device ->
        device.negotiates = false
        assertFalse(assertNotNull(device.open()).localTorrent)
        assertEquals(listOf(Open(torrent.id, "gateway", null)), device.opens.snapshot())
    }

    private fun NativeTorrentApp.startsBestMatch() = clock.act {
        val rows = listOf(torrent, otherTorrent, direct)
        app.startBestMatch(RankedSources(rows, interimSourceGroups(rows)), torrent)
    }

    @Test fun bestMatchMovesOnToOtherSourcesAndNeverToTheGateway() = NativeTorrentApp().use { device ->
        device.runtime = Runtime.Fails
        device.startsBestMatch()
        assertEquals(otherTorrent.id, device.state.fallbackNotice?.next?.id)
        assertEquals("worker_open:TimeoutException", device.reports.snapshot().single().getValue("detail").jsonPrimitive.content)
        device.clock.until("the direct source") { device.state.playback != null }
        assertEquals(listOf(Open(torrent.id, "native_torrent", null), Open(otherTorrent.id, "native_torrent", null), Open(direct.id, "direct", null)),
            device.opens.snapshot())
    }

    @Test fun bestMatchMovesOnFromATorrentThatShowedNothing() = NativeTorrentApp().use { device ->
        device.startsBestMatch()
        device.fails(device.playing())
        assertEquals(otherTorrent.id, device.state.fallbackNotice?.next?.id)
        device.clock.until("the next torrent") { device.state.playingSource?.id == otherTorrent.id && device.state.playback != null }
        assertEquals(listOf(torrent.id, otherTorrent.id), device.opens.snapshot().map { it.source })
        device.assertOnlyThisDevice()
    }

    @Test fun stoppingBestMatchLeavesTheTorrentsOwnFailureToRetry() = NativeTorrentApp().use { device ->
        device.runtime = Runtime.Fails
        device.startsBestMatch()
        device.clock.act { device.app.stopBestMatchFallback() }
        device.clock.pass(10.seconds)
        device.assertItsOwnFailure()
        device.runtime = Runtime.Works
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(List(2) { Open(torrent.id, "native_torrent", null) }, device.opens.snapshot())
    }

    @Test fun aLostTorrentThatCannotComeBackKeepsThePlayerAndItsPlace() = NativeTorrentApp().use { device ->
        device.startsBestMatch()
        val lost = device.playing()
        lost.reportTimingTracks(PlaybackTracks(audio = listOf(main.copy(selected = false), commentary.copy(selected = true))))
        device.shows(lost, LATER)
        device.leaseFailure = RemoteFailure(410, "This playback has ended.")
        device.runtime = Runtime.Fails
        device.clock.pass(2.minutes)
        device.assertItsOwnFailure()
        assertNull(device.state.fallbackNotice)
        assertEquals(LATER, device.state.openFailure?.positionMillis)
        assertEquals(2, device.acquisitions)
        device.leaseFailure = null
        device.runtime = Runtime.Works
        device.retry()
        val again = device.playing()
        assertEquals(LATER, again.positionMillis)
        assertEquals(PlayerCommand.SelectTrack(PlaybackTrackKind.Audio, commentary.id),
            again.restoredTrackCommands(PlaybackTracks(audio = listOf(main, commentary))).first())
        device.assertOnlyThisDevice()
    }

    private fun NativeTorrentApp.losesItsLease(vararg found: SourceCandidate) {
        shows(assertNotNull(open()), LATER)
        foundAgain = found.toList()
        leaseFailure = RemoteFailure(404, "This playback is unavailable.", code = "playback_not_found")
        clock.pass(2.minutes)
        leaseFailure = null
    }

    @Test fun aLostTorrentFoundAgainIsNotHandedToTheGateway() = NativeTorrentApp().use { device ->
        val again = torrent.copy(id = "sintel-again")
        device.negotiatesOnce = true
        device.losesItsLease(again)
        device.assertItsOwnFailure(again.id)
        assertEquals(1, device.opens.size)
        device.negotiatesOnce = false
        device.retry()
        assertTrue(device.playing().localTorrent)
        assertEquals(Open(again.id, "native_torrent", LATER), device.opens.snapshot().last())
        device.assertOnlyThisDevice()
    }

    @Test fun aLostTorrentIsNotReplacedByAnotherRelease() = NativeTorrentApp().use { device ->
        device.losesItsLease(torrent.copy(id = "sintel-remux", label = "Sintel 2160p", source_fingerprint = "another-file"))
        device.assertItsOwnFailure()
        assertEquals(1, device.opens.size)
    }

    @Test @Each("asked") fun anotherSourceStartsWhereTheFailedTorrentWasAskedFor(asked: Asked) {
        for (opened in listOf(false, true)) NativeTorrentApp().use { device ->
            if (!opened) device.runtime = Runtime.Fails
            device.asksFor(asked)
            if (opened) device.fails(device.playing())
            device.clock.act { device.app.chooseAnotherSource() }
            assertTrue(device.state.playerSources)
            assertEquals(torrent.id, device.state.playingSource?.id)
            device.clock.act { device.app.pickPlayerSource(direct) }
            assertEquals(asked.placeMillis, device.playing().positionMillis, "opened: $opened")
            assertEquals(listOf(torrent.id to "native_torrent", direct.id to "direct"), device.opens.snapshot().map { it.source to it.delivery })
        }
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
        device.clock.act { device.app.closePlayer() }
        assertEquals(Screen.Sources, device.state.screen)
        assertTrue(torrent.id in device.state.sources.map { it.id })
        assertEquals(torrent.id, device.state.playingSource?.id)
        assertNull(device.state.playbackFailure)
        assertEquals(1, device.opens.size)
    }
}
