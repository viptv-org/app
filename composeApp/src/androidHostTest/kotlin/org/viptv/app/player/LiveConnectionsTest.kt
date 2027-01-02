package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.viptv.app.features.player.PlaybackFailure

@UnstableApi
@Config(shadows = [PacedSound::class])
class LiveConnectionsTest : ChannelTest() {
    private val heard = HeardSeconds()
    private val position get() = session.player.currentPosition
    private val over get() = state.liveReconnecting || state.playbackFailure != null
    private fun live(seconds: IntRange) = live(TransportStreamFile.steady(seconds))

    @Test fun aQuietSpellOfTenSecondsKeepsTheConnection() {
        tunesTo(live(TransportStreamFile.steady(0 until 24), TransportStreamFile.steady(24 until 60), quietMillis = 10_000)) { server ->
            val quietUntil = System.currentTimeMillis() + 11_000
            watches(stepMillis = 10) { System.currentTimeMillis() > quietUntil }
            watchesOn { position > 30_000 || server.connections > 1 }
            assertEquals(1, server.connections)
            assertEquals(emptyList(), stops())
        }
    }

    @Test fun aConnectionThatEndsIsFollowedByTheNextWithoutAStop() {
        tunesTo(live(0 until 30), live(28 until 60), live(58 until 90)) { server ->
            watches(stepMillis = 100) { stops().isNotEmpty() || server.connections == 3 && session.player.mediaItemCount == 1 && position in 2_000..10_000 }
            assertEquals(emptyList(), stops())
            assertEquals(3, server.connections)
            assertEquals(1, opened.size)
            assertNull(viewer.liveRecovery)
            assertFalse(state.liveReconnecting || state.paused || state.playbackEnded)
            assertFalse(session.player.hasPreviousMediaItem())
            assertEquals((0 until 62).toList(), heard.inARow().take(62))
        }
    }

    @Test fun aNextConnectionInAnotherFormatPlaysFromItsStart() {
        tunesTo(live(0 until 30), live(FragmentedMp4File.of(30, FragmentedMp4File.Index.None))) { server ->
            watches(stepMillis = 100) { stops().isNotEmpty() || server.connections == 2 && session.player.mediaItemCount == 1 && position in 2_000..10_000 }
            assertEquals(emptyList(), stops())
            assertEquals(2, server.connections)
        }
    }

    @Test fun aLoadStartedAgainWhileItsServerIsQuietKeepsItsNewConnection() {
        fun startedOver(seconds: IntRange) = TransportStreamFile.steady(seconds, shift = -1_109)
        tunesTo(live(1_000 until 1_012), live(startedOver(1_100 until 1_106), startedOver(1_106 until 1_108), quietMillis = 8_000),
            live(startedOver(1_107 until 1_115), startedOver(1_115 until 1_135), quietMillis = 6_000)) { server ->
            watches { PlayerFact.Status("Ended") in facts.snapshot() }
            watches(stepMillis = 10) { position > 500 }
            session.player.seekTo(0)
            watchesOn(stepMillis = 10) { server.connections > 3 || (heard.all().lastOrNull() ?: 0) >= 1_118 }
            assertEquals(3, server.connections)
        }
    }

    @Test fun theSoundTrackAndTheProgrammeStayWithTheNextConnection() {
        tunesTo(live(0 until 30), live(28 until 60)) { server ->
            watches(stepMillis = 100) { stops().isNotEmpty() || session.player.hasNextMediaItem() }
            session.sessionMetadata(MediaSessionMetadata("Channel", artist = "Second", kind = MediaSessionKind.Channel))
            watchesOn { stops().isNotEmpty() || position in 1_000..8_000 && !session.player.hasNextMediaItem() }
            assertEquals(emptyList(), stops())
            assertEquals(2, server.connections)
            assertEquals("Second", session.player.mediaMetadata.artist.toString())
            val tracks = facts.snapshot().filterIsInstance<PlayerFact.Tracks>().flatMap { it.options.audio }
            assertEquals(1, tracks.map { it.id }.distinct().size)
            assertTrue(tracks.last().selected)
        }
    }

    @Test fun aRefusedNextConnectionGoesToRecoveryAfterTheMediaInHand() {
        tunesTo(live(0 until 30), refused(403)) { server ->
            watches(stepMillis = 100) { over }
            assertTrue(state.liveReconnecting)
            assertEquals(1, viewer.liveRecovery?.attempts)
            assertEquals((0 until 30).toList(), heard.inARow())
            assertTrue(server.connections in 2..8, "${server.connections} connections")
        }
    }

    @Test fun anEndWhilePausedOpensNothingUntilPlay() {
        tunesTo(live(0 until 30), live(28 until 60)) { server ->
            watches(stepMillis = 100) { position > 21_000 || stops().isNotEmpty() }
            session.pause()
            val before = server.connections
            repeat(50) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); session.progress() }
            assertEquals(before, server.connections)
            watchesOn { stops().isNotEmpty() || server.connections == 2 && position in 1_000..8_000 }
            assertEquals(emptyList(), stops())
        }
    }

    @Test fun aClipThatRepeatsIsNotPlayedAgainAndUsesATry() {
        tunesTo(live(0 until 30)) { server ->
            watches(stepMillis = 100) { over }
            assertTrue(state.liveReconnecting)
            assertEquals(1, viewer.liveRecovery?.attempts)
            assertEquals(2, server.connections)
            assertEquals((0 until 30).toList(), heard.inARow())
        }
    }

    @Test fun aClipThatTurnsOutToRepeatAtTheLastMomentIsNotOpenedOnceMore() {
        val late = CountDownLatch(1)
        tunesTo(live(0 until 30), LiveAnswer(live(0 until 30).parts, held = late)) { server ->
            watches(stepMillis = 100) { position > 28_000 }
            late.countDown()
            watchesOn { over }
            assertEquals(2, server.connections)
            assertEquals(1, viewer.liveRecovery?.attempts)
        }
    }

    @Test fun aRecordingThatDoesNotSayItEndsIsKnownByStartingAgain() {
        tunesTo(live(0 until 62)) {
            watches(stepMillis = 200) { over }
            assertEquals(PlaybackFailure.RecordingEnded, state.playbackFailure)
            assertEquals(1, opened.size)
        }
    }

    @Test fun aNextConnectionThatStatesItsEndIsNotPlayed() {
        tunesTo(live(0 until 30), sized(TransportStreamFile.steady(100 until 130))) {
            watches(stepMillis = 100) { over }
            assertTrue(state.liveReconnecting)
            assertEquals((0 until 30).toList(), heard.inARow())
        }
    }

    @Test fun liveConnectionsOfEqualLengthGoOn() {
        tunesTo(live(0 until 64), live(64 until 128), live(128 until 192)) { server ->
            do {
                watches(stepMillis = 200) { server.connections == 3 && session.player.mediaItemCount == 1 || PlayerFact.Status("Ended") in facts.snapshot() }
            } while (state.liveReconnecting && server.connections < 3)
            assertNull(state.playbackFailure)
            assertEquals(3, server.connections)
        }
    }

    @Test fun titlesInTheStreamAreNotPlayedAsMedia() {
        TitledServer(TransportStreamFile.steady(0 until 30), every = 500).use { server ->
            tunesTo({ server.address }) {
                watches(stepMillis = 100) { over || position > 15_000 }
                assertFalse(over)
                assertEquals(List(100) { it * 128 / 1_000 }, heard.all().take(100))
            }
        }
    }

    @Test fun aConnectionThatBrokeOffEarlyIsNoSignOfARepeatingClip() {
        tunesTo(broken(TransportStreamFile.steady(0 until 8)), live(0 until 62), live(62 until 90)) { server ->
            watches(stepMillis = 200) { over || server.connections == 3 && session.player.mediaItemCount == 1 }
            assertFalse(over)
            assertEquals(3, server.connections)
        }
    }

    private fun HeardSeconds.inARow() = all().let { all -> all.filterIndexed { index, second -> index == 0 || all[index - 1] != second } }
    private fun stops() = facts.snapshot().dropWhile { it != PlayerFact.Status("Playing") }
        .filter { it is PlayerFact.Status && it.name != "Playing" && it.name != "Paused" || it == PlayerFact.Failed || it == PlayerFact.Stuck }
}
