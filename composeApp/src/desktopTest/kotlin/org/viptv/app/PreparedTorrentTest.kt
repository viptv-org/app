package org.viptv.app

import io.ktor.http.HttpStatusCode
import org.junit.runner.RunWith
import org.viptv.app.NativeTorrentApp.Companion.LATER
import org.viptv.app.NativeTorrentApp.Companion.LENGTH
import org.viptv.app.NativeTorrentApp.Companion.SAVED
import org.viptv.app.NativeTorrentApp.Companion.direct
import org.viptv.app.NativeTorrentApp.Companion.episodes
import org.viptv.app.NativeTorrentApp.Companion.otherTorrent
import org.viptv.app.NativeTorrentApp.Companion.seasonDetail
import org.viptv.app.NativeTorrentApp.Companion.torrent
import org.viptv.app.NativeTorrentApp.Open
import org.viptv.app.NativeTorrentApp.Promotion
import org.viptv.app.NativeTorrentApp.Runtime
import org.viptv.app.connection.RankedSources
import org.viptv.app.connection.interimSourceGroups
import org.viptv.app.features.player.PlaybackFailure
import org.viptv.app.player.PlayerFact
import org.viptv.app.state.*
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@RunWith(CaseRunner::class)
class PreparedTorrentTest {
    private fun preparing(source: SourceCandidate = otherTorrent, during: NativeTorrentApp.() -> Unit) = NativeTorrentApp().use { device ->
        val (first, second) = episodes
        device.app.nextSourcePreparer = NextSourcePreparer { _, _, _, _, _, _ ->
            val rows = listOf(source, direct)
            PreparedNextSource(source, RankedSources(rows, interimSourceGroups(rows)))
        }
        device.app.updateState { it.copy(sourceTitle = first, detail = seasonDetail)
            .withSourceList(first, rows = listOf(torrent), complete = true) }
        val input = assertNotNull(device.open())
        device.shows(input, LATER)
        device.app.updateState { it.copy(nextEpisode = second, nextEpisodeLoading = false) }
        device.clock.act { device.app.observePlaybackFor(input, PlayerFact.Progress(LENGTH - 100_000, LENGTH)) }
        assertEquals(listOf(source.id), device.prepared.snapshot().map { it.source })
        assertNotNull(device.app.nextEpisodePreparedLease)
        device.during()
    }

    private fun NativeTorrentApp.next() = clock.act { app.playEpisode(episodes[1]) }

    private fun NativeTorrentApp.assertWaitsForTheViewer(source: String = otherTorrent.id) = repeat(2) {
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertEquals(Screen.Player, state.screen)
        assertEquals(episodes[1], state.sourceTitle)
        assertEquals(source, state.playingSource?.id)
        assertNull(state.playback)
        assertNull(state.error)
        assertNull(state.fallbackNotice)
        assertNull(state.bestMatch)
        assertEquals(listOf(torrent.id), opens.snapshot().map { it.source })
        assertEquals(1, prepared.size)
        assertEquals(1, closed.snapshot().count { it == "prepared-1" })
        clock.pass(3.minutes)
    }

    enum class Fails(internal val promotion: Promotion, val acquisitions: Int) {
        Acquiring(Promotion.Native, 1), ThroughTheGateway(Promotion.Gateway, 0), AsADirectFile(Promotion.Direct, 0),
        OnTheServer(Promotion.Failed, 0), Refused(Promotion.Refused, 0), InTime(Promotion.NeverReady, 0),
    }
    private val fails = Fails.entries

    @Test @Each("fails") fun aPreparedTorrentThatCannotStartWaitsForRetry(case: Fails) = preparing {
        promotion = case.promotion
        if (case == Fails.Acquiring) runtime = Runtime.Fails
        next()
        clock.until("the failure", timeout = 151.seconds) { state.playbackFailure != null }
        assertWaitsForTheViewer()
        assertEquals(listOf("prepared-1"), promoted.snapshot())
        assertEquals(1 + case.acquisitions, acquisitions)
        runtime = Runtime.Works
        retry()
        assertTrue(playing().localTorrent)
        assertEquals(SAVED, playing().positionMillis)
        assertFalse(state.paused)
        assertEquals(episodes[1], state.sourceTitle)
        assertEquals(listOf(Open(torrent.id, "native_torrent", null), Open(otherTorrent.id, "native_torrent", null)), opens.snapshot())
        assertEquals(2 + case.acquisitions, acquisitions)
    }

    @Test fun aPreparedTorrentStartsOnThisDevice() = preparing {
        next()
        clock.until("the next episode") { state.playback != null }
        assertEquals("prepared-1", playing().id)
        assertTrue(playing().localTorrent)
        assertEquals(1, opens.size)
        assertEquals(2, acquisitions)
        assertFalse("prepared-1" in closed.snapshot())
    }

    @Test fun aPreparedTorrentThatShowsNothingWaitsForRetry() = preparing {
        next()
        clock.until("the next episode") { state.playback != null }
        fails(playing())
        assertNotNull(state.playback)
        assertNull(state.fallbackNotice)
        clock.pass(3.minutes)
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertEquals(otherTorrent.id, state.playingSource?.id)
        assertEquals(1, opens.size)
        assertEquals(2, acquisitions)
    }

    enum class Lost(val answer: Pair<String, HttpStatusCode>) {
        Released("""{"code":"playback_not_found","error":"This playback is unavailable."}""" to HttpStatusCode.NotFound),
        MovedToTheGateway("""{"plan":{"kind":"gateway"}}""" to HttpStatusCode.OK),
        MovedToADirectFile("""{"plan":{"kind":"direct"}}""" to HttpStatusCode.OK),
    }
    private val lost = Lost.entries

    @Test @Each("lost") fun aPreparedTorrentTheServerLetGoIsNotStartedAnotherWay(case: Lost) = preparing {
        preparedHeartbeat = case.answer
        promotion = Promotion.Refused
        clock.pass(90.seconds)
        assertNull(state.playbackFailure)
        next()
        assertTrue("prepared-1" in closed.snapshot())
        assertEquals(PlaybackFailure.Failed, state.playbackFailure)
        assertEquals(otherTorrent.id, state.playingSource?.id)
        clock.pass(3.minutes)
        assertEquals(1, opens.size)
        assertEquals(1, prepared.size)
        assertEquals(1, acquisitions)
        retry()
        assertTrue(playing().localTorrent)
        assertEquals(2, opens.size)
    }

    @Test fun aTorrentTheListDidNotLabelKeepsItsNativePlan() = preparing(otherTorrent.copy(delivery = null)) {
        promotion = Promotion.Gateway
        next()
        clock.until("the failure") { state.playbackFailure != null }
        assertWaitsForTheViewer()
        negotiates = false
        retry()
        assertNull(state.playback)
        assertEquals(1, opens.size)
    }
}
