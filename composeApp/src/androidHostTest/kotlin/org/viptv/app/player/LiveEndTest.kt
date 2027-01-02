package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.viptv.app.features.player.PlaybackFailure

@UnstableApi
class LiveEndTest : ChannelTest() {
    private val served = ConcurrentHashMap<String, ByteArray>()

    @Test fun aChannelWhoseConnectionClosesReconnects() {
        tunes("channel.ts", sized = false) {
            repeat(2) { round ->
                served["channel.ts"] = TransportStreamFile.of(round * 12 until (round + 1) * 12)
                watches { PlayerFact.Status("Ended") in facts.snapshot() }
                assertTrue(state.liveReconnecting && !state.paused && !state.playbackEnded)
                assertEquals(round + 1, viewer.liveRecovery?.attempts)
            }
            assertEquals(2, opened.size)
        }
    }

    @Test fun aReconnectThatBringsTheSameSecondsIsNotShownAndTriedAgain() {
        served["channel.ts"] = TransportStreamFile.of(0 until 12)
        tunes("channel.ts", sized = false) {
            watches { PlayerFact.Status("Ended") in facts.snapshot() }
            watches { viewer.liveRecovery?.attempts == 2 }
            assertTrue(state.liveReconnecting && facts.snapshot().none { it is PlayerFact.Presentation })
        }
    }

    @Test fun aChannelWhosePlaylistIsOverReconnectsAndDoesNotPlayTheOldSeconds() {
        served["channel.m3u8"] = playlist(0 until 4)
        (0 until 5).forEach { served["$it.ts"] = TransportStreamFile.of(it * PART_SECONDS until (it + 1) * PART_SECONDS) }
        tunes("channel.m3u8") {
            watches {
                if (facts.snapshot().any { it is PlayerFact.Presentation }) served["channel.m3u8"] = playlist(0 until 5, over = true)
                state.liveReconnecting || state.playbackEnded || state.paused
            }
            assertTrue(PlayerFact.Status("Ended") in facts.snapshot())
            assertTrue(state.liveReconnecting)
            watches { state.playback == null || state.playbackFailure != null }
            assertTrue(state.liveReconnecting)
            assertEquals(2, viewer.liveRecovery?.attempts)
        }
    }

    @Test fun aRecordingListedAsAChannelEndsForGood() {
        served["file.ts"] = TransportStreamFile.of(0 until 72)
        served["list.m3u8"] = playlist(0 until 12, over = true)
        (0 until 12).forEach { served["$it.ts"] = TransportStreamFile.of(it * PART_SECONDS until (it + 1) * PART_SECONDS) }
        for (name in listOf("file.ts", "list.m3u8")) tunes(name) {
            watches(stepMillis = 250) { state.liveReconnecting || state.playbackEnded || state.playbackFailure != null }
            assertEquals(PlaybackFailure.RecordingEnded, state.playbackFailure, name)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2))
            assertFalse(state.liveReconnecting, name)
            assertEquals(1, opened.size, name)
        }
    }

    private fun playlist(parts: IntRange, over: Boolean = false) = ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$PART_SECONDS\n#EXT-X-MEDIA-SEQUENCE:${parts.first}\n" +
        parts.joinToString("") { "#EXTINF:$PART_SECONDS.0,\n$it.ts\n" } + if (over) "#EXT-X-ENDLIST\n" else "").encodeToByteArray()

    private fun tunes(name: String, sized: Boolean = true, check: () -> Unit) =
        LocalServer(served, sized).use { server -> tunesTo({ server.address(name) }, check) }
}

private const val PART_SECONDS = 6
