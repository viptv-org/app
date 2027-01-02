package org.viptv.app.player

import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@UnstableApi
@Config(shadows = [PacedSound::class])
class LiveConnectionLogTest : ChannelTest() {
    private fun live(seconds: IntRange) = live(TransportStreamFile.steady(seconds))
    private val over get() = state.liveReconnecting || state.playbackFailure != null
    private fun lines() = ShadowLog.getLogsForTag("VIPTV_PLAYER").map { it.msg }.filter { it.startsWith("live_connection ") }
        .map { line -> line.split(' ').drop(1).associate { it.substringBefore('=') to it.substringAfter('=') } }
    private fun Map<String, String>.seconds(name: String) = getValue(name).toDouble()
    private fun JsonObject.start() = getValue("live_start_seconds").jsonPrimitive.double

    @Before fun noLinesYet() = ShadowLog.clear()

    @Test fun eachConnectionSaysHowItEndedAndWhereTheNextOneStarts() {
        tunesTo(live(0 until 30), live(28 until 60), live(65 until 95)) { server ->
            watches(stepMillis = 100) { server.connections == 2 && session.player.mediaItemCount == 1 }
            assertEquals(-1.9, assertNotNull(opened.single().stats.drain()).start(), 0.15)
            watchesOn { server.connections == 3 && session.player.mediaItemCount == 1 }
            val (first, second, third) = lines()
            assertEquals(listOf("eof", "eof", "eof"), listOf(first, second, third).map { it["end"] })
            assertFalse("start_s" in first)
            assertEquals(10.0, first.seconds("first_s"), 0.15)
            assertEquals(40.0, first.seconds("last_s"), 0.15)
            assertEquals(30_000.0, first.seconds("media_ms"), 150.0)
            assertTrue(first.seconds("bytes") > 100_000 && first.seconds("open_ms") >= 0)
            assertEquals(-1.9, second.seconds("start_s"), 0.15)
            assertEquals(5.1, third.seconds("start_s"), 0.15)
            assertEquals(listOf("dropped", "false", "kept"), listOf(second.getValue("did"), second.getValue("clock_restarted"), third.getValue("did")))
        }
    }

    @Test fun aReconnectComparesWithTheLastPictureOfThePlayerBefore() {
        tunesTo(live(0 until 30), sized(TransportStreamFile.steady(100 until 130)), live(25 until 60)) {
            watches(stepMillis = 100) { over }
            watches(stepMillis = 100) { session.player.currentPosition > 3_000 }
            assertEquals(2, opened.size)
            val reconnected = lines().first { it["first_s"].orEmpty().startsWith("35.") }
            assertEquals(-4.9, reconnected.seconds("start_s"), 0.3)
            assertFalse("start_s" in lines().first { it["first_s"].orEmpty().startsWith("110.") })
        }
    }

    @Test fun aPlayerThatIsClosedEarlyLeavesThePictureItWasShowing() {
        tunesTo(live(0 until 30)) {
            watches(stepMillis = 100) { session.player.currentPosition > 12_000 }
            val position = session.player.currentPosition
            viewer.lastLivePicture.let { picture ->
                session.close()
                val start = assertNotNull(picture.join((10 * 90_000L), android.os.SystemClock.elapsedRealtime())).startMillis
                assertEquals(-position.toDouble(), assertNotNull(start).toDouble(), 300.0)
            }
        }
    }

    @Test fun aBrokenAndARefusedConnectionSaySoWithoutAnAddress() {
        tunesTo(broken(TransportStreamFile.steady(0 until 8)), live(0 until 30), refused(403)) {
            watches(stepMillis = 100) { over }
            val ends = lines().map { it.getValue("end") }
            assertEquals("eof", ends[1])
            assertTrue(ends[0] !in setOf("eof", "closed"), "$ends")
            assertEquals("http_403", ends[2])
            assertFalse(ShadowLog.getLogsForTag("VIPTV_PLAYER").any { "127.0.0.1" in it.msg || "channel.ts" in it.msg })
        }
    }

    @Test fun aServerThatStartsItsClockOverIsReportedAsThat() {
        val later = TransportStreamFile.of(0 until 30, clockAt = { 5_000 + it })
        tunesTo(live(later), live(TransportStreamFile.of(0 until 30, clockAt = { 1 + it }))) { server ->
            watches(stepMillis = 100) { server.connections == 2 && session.player.mediaItemCount == 1 || over }
            val report = assertNotNull(opened.first().stats.drain())
            assertTrue(report.getValue("live_clock_restarted").jsonPrimitive.boolean)
            assertFalse("live_start_seconds" in report)
        }
    }
}
