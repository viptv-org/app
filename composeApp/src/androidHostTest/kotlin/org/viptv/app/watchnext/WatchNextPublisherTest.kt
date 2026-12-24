package org.viptv.app.watchnext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.viptv.app.assertHolds
import org.viptv.app.awaitState
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.Profile
import org.viptv.app.player.PlaybackInput
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.enteringHome
import org.viptv.app.state.removeFromContinueWatching
import org.viptv.app.state.updateState
import org.viptv.engine.wire.HistoryEntry
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class WatchNextPublisherTest {
    private lateinit var tv: WatchNextFixture

    @Before fun start() { tv = WatchNextFixture().apply { connect() } }
    @After fun stop() = tv.close()

    private suspend fun shows(vararg titles: String) =
        awaitState(what = "home screen row ${titles.toList()}, last seen ${tv.provider.titles()}") { tv.provider.titles() == titles.toList() }

    private suspend fun following(vararg entries: org.viptv.engine.wire.ContinuationEntry) {
        tv.lists("1", *entries)
        tv.show(tv.signedIn())
        tv.follow()
        shows(*entries.map { listOfNotNull(it.card.title, it.card.identity.episode?.let { at -> "E${at.episode}" }).joinToString(" ") }.toTypedArray())
    }

    @Test fun theRowIsTheAppsContinueWatchingInTheSameOrder() = runBlocking {
        following(entry(episode("Show", 4), 30), entry(movie("Film"), 20), entry(episode("Other", 2, 0.2), 10))
    }

    @Test fun aTitleTheAppListsFirstStaysFirstEvenWhenItWasWatchedEarlier() = runBlocking {
        following(entry(episode("New episode", 5), 1), entry(movie("Film"), 20), entry(movie("Older film"), 10))
    }

    @Test fun onlyTheTitleThatChangedIsWritten() = runBlocking {
        following(entry(movie("Film", 0.2), 20), entry(movie("Other"), 10))
        tv.provider.writes.clear()
        tv.changed("1", entry(movie("Film", 0.6), 40), entry(movie("Other"), 10))
        awaitState(what = "the new position") { tv.provider.row("Film").getAsLong("last_playback_position_millis") == 3_600_000L }
        assertEquals(listOf("update Film"), tv.provider.writes.toList())
    }

    @Test fun watchingAnOlderTitleMovesItToTheFront() = runBlocking {
        following(entry(movie("Film"), 20), entry(movie("Other"), 10))
        tv.provider.writes.clear()
        tv.changed("1", entry(movie("Other", 0.6), 30), entry(movie("Film"), 20))
        shows("Other", "Film")
        assertEquals(listOf("update Other"), tv.provider.writes.toList())
    }

    @Test fun theNextEpisodeReplacesTheFinishedOneInTheSameRow() = runBlocking {
        following(entry(episode("Show", 3, 0.5), 20))
        val before = tv.provider.row("Show")
        tv.changed("1", entry(episode("Show", 4), 30))
        shows("Show E4")
        val after = tv.provider.row("Show")
        assertEquals(before.contentKey(), after.contentKey())
        assertEquals(1L, after.getAsLong("watch_next_type"))
        assertEquals(null, after.getAsString("last_playback_position_millis"), "the finished episode's position is gone")
    }

    @Test fun finishedAndRemovedTitlesLeave() = runBlocking {
        following(entry(movie("Finished"), 30), entry(movie("Removed"), 20), entry(movie("Kept"), 10))
        tv.changed("1", entry(movie("Removed"), 20), entry(movie("Kept"), 10))
        shows("Removed", "Kept")
        tv.lists("1", entry(movie("Kept"), 10))
        tv.controller.removeFromContinueWatching(movie("Removed"))
        shows("Kept")
    }

    @Test fun aProfileSwitchClearsTheRowBeforeTheServerAnswers() = runBlocking {
        following(entry(movie("Mine"), 20))
        tv.lists("2", entry(movie("Theirs"), 30))
        tv.held = true
        tv.controller.updateState { it.enteringHome("2") }
        shows()
        tv.show(tv.signedIn("2"))
        awaitState(what = "the other profile's request") { tv.reads.contains("2") }
        assertEquals(emptyList(), tv.provider.all())
        tv.held = false; tv.answers.trySend(Unit)
        shows("Theirs")
    }

    @Test fun aSwitchSeenOnlyAtItsEndStillDropsTheOldProfileFirst() = runBlocking {
        following(entry(movie("Mine"), 20))
        tv.down = true
        tv.show(tv.signedIn("2"))
        shows()
    }

    @Test fun aRequestInFlightDuringASwitchNeverPublishes() = runBlocking {
        following(entry(movie("Mine"), 20))
        tv.held = true
        tv.changed("1", entry(movie("Late"), 40), entry(movie("Mine"), 20))
        val seen = tv.reads.size
        awaitState(what = "a request in flight") { tv.reads.size >= seen && tv.reads.count { it == "1" } == 2 }
        tv.controller.updateState { it.enteringHome("2") }
        shows()
        tv.held = false; tv.answers.trySend(Unit)
        assertHolds(300.milliseconds, "an empty row") { tv.provider.all().isEmpty() }
    }

    @Test fun signingOutAnExpiredSessionAndARemovedProfileClearTheRow() = runBlocking {
        for (left in listOf(ApplicationState(), ApplicationState(error = "Session expired. Sign in again."),
            tv.signedIn().copy(selectedProfile = null, screen = Screen.Profiles, home = null))) {
            tv.lists("1", entry(movie("Film"), 20))
            tv.show(tv.signedIn())
            val job = tv.follow()
            shows("Film")
            tv.show(left)
            shows()
            job.cancel()
        }
    }

    @Test fun anotherAccountOrServerWithTheSameProfileIdStartsEmpty() = runBlocking {
        following(entry(movie("Film"), 20))
        tv.down = true
        tv.show(tv.signedIn(account = "someone-else"))
        shows()
        tv.down = false
        tv.show(tv.signedIn())
        shows("Film")
        tv.down = true
        tv.connect("https://other.example")
        tv.show(tv.signedIn().copy(notice = null, busy = true, home = tv.home("1").copy(rows = emptyList())))
        shows()
    }

    @Test fun kidsAndLockedProfilesAndUnknownOnesPublishNothing() = runBlocking {
        tv.lists("1", entry(movie("Film"), 20))
        tv.follow()
        for (hidden in listOf(tv.signedIn(kids = true), tv.signedIn(restricted = true), tv.signedIn(locked = true), tv.signedIn(management = false))) {
            tv.show(tv.signedIn())
            shows("Film")
            val reads = tv.reads.size
            tv.show(hidden)
            shows()
            assertHolds(100.milliseconds, "no request for a hidden profile") { tv.reads.size == reads && tv.provider.all().isEmpty() }
        }
    }

    @Test fun startingOfflineOrAnUnreachableServerLeavesTheRowAlone() = runBlocking {
        following(entry(movie("Film"), 20))
        for (unknown in listOf(ApplicationState(starting = true), ApplicationState(startupRetryable = true),
            ApplicationState(offlineSession = true, screen = Screen.Downloads))) {
            tv.show(unknown)
            assertHolds(100.milliseconds, "the row") { tv.provider.titles() == listOf("Film") }
        }
        tv.down = true
        tv.controller.mutable.value = tv.signedIn().copy(home = tv.home("1").copy(rows = emptyList()))
        assertHolds(200.milliseconds, "the row while the server is down") { tv.provider.titles() == listOf("Film") }
    }

    @Test fun playbackWritesNothingUntilItStopsOrTheAppIsLeft() = runBlocking {
        following(entry(movie("Film", 0.2), 20))
        val reads = tv.reads.size
        val playing = tv.signedIn().copy(screen = Screen.Player, playback = PlaybackInput("lease", "https://media.example/a.m3u8"))
        tv.show(playing)
        for (progress in listOf(0.3, 0.4, 0.5)) {
            tv.changed("1", entry(movie("Film", progress), 30))
            assertHolds(40.milliseconds, "no request while playing") { tv.reads.size == reads }
        }
        val saved = CompletableDeferred<Unit>()
        tv.controller.progressJob = tv.scope.launch { saved.await() }
        tv.controller.inFront.value = false
        assertHolds(60.milliseconds, "the saved position is awaited") { tv.reads.size == reads }
        saved.complete(Unit)
        awaitState(what = "the position when the app was left") { tv.provider.row("Film").getAsLong("last_playback_position_millis") == 3_000_000L }
        tv.controller.inFront.value = true
        tv.lists("1", entry(movie("New"), 50), entry(movie("Film", 0.6), 40))
        tv.show(tv.signedIn().copy(home = tv.home("1").copy(rows = emptyList())))
        shows("New", "Film")
    }

    private suspend fun removedByTheCheckBehindTheApp() {
        following(entry(movie("Film"), 20))
        tv.controller.inFront.value = false
        tv.shelf.settle(tv.shelf.memory(), RowAnswer.Clear)
        assertHolds(100.milliseconds, "nothing is shown while the app is behind") { tv.provider.all().isEmpty() }
    }

    @Test fun aRowTheCheckRemovedIsBackOnceTheAppReturnsAndHasAskedWhatChanged() = runBlocking {
        removedByTheCheckBehindTheApp()
        val asked = CompletableDeferred<Unit>()
        tv.controller.quietJob = tv.scope.launch { asked.await() }
        tv.controller.inFront.value = true
        assertHolds(150.milliseconds, "the server is asked first") { tv.provider.all().isEmpty() }
        asked.complete(Unit)
        shows("Film")
    }

    @Test fun aRowTheCheckRemovedStaysAwayWhenTheProfileIsAKidsProfileNow() = runBlocking {
        removedByTheCheckBehindTheApp()
        val reads = tv.reads.size
        tv.controller.quietJob = tv.scope.launch { tv.show(tv.signedIn(kids = true)) }
        tv.controller.inFront.value = true
        assertHolds(300.milliseconds, "an empty row") { tv.provider.all().isEmpty() && tv.reads.size == reads }
    }

    @Test fun aFailedReadIsTriedAgain() = runBlocking {
        tv.down = true
        tv.lists("1", entry(movie("Film"), 20))
        tv.show(tv.signedIn())
        tv.held = true
        tv.follow()
        awaitState(what = "the first read") { tv.reads.size == 1 }
        tv.answers.trySend(Unit)
        awaitState(what = "the second read") { tv.reads.size == 2 }
        tv.down = false; tv.answers.trySend(Unit)
        shows("Film")
    }

    @Test fun atMostOneHomeRowOfTitlesIsPublished() = runBlocking {
        tv.lists("1", *(1..20).map { entry(movie("Film $it"), 100L - it) }.toTypedArray())
        tv.show(tv.signedIn())
        tv.follow()
        shows(*(1..12).map { "Film $it" }.toTypedArray())
    }

    @Test fun onThisDeviceTheHomeRowIsPublishedAndALockedProfileIsNot() = runBlocking {
        val card = movie("Local film")
        tv.controller.connection?.close(); tv.controller.connection = null
        tv.controller.local = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(LocalConnection::class.java)) { _, method, _ ->
            if (method.name == "history") listOf(HistoryDisplay(HistoryEntry(card, WATCHED_AT), "Today")) else error(method.name)
        } as LocalConnection
        tv.lists("1", entry(card, 0))
        val open = tv.signedIn(management = false).copy(localMode = true)
        tv.show(open)
        tv.follow()
        shows("Local film")
        assertEquals(3_000_000L, tv.provider.row("Local film").getAsLong("last_playback_position_millis"))
        tv.show(open.copy(profiles = listOf(Profile("1", "Mine", null, locked = true))))
        shows()
        assertTrue(tv.reads.isEmpty())
        tv.controller.local = null
    }
}
