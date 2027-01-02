package org.viptv.app.player

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import java.time.Duration
import kotlin.test.assertEquals
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@UnstableApi
@Config(shadows = [PacedSound::class])
class LiveJumpTest : ChannelTest() {
    private val heard = HeardSeconds()

    private data class Jump(val atMillis: Long, val seconds: Int)

    @Test fun steadyBacklog() = measures("steady", List(4) { Connection(backlog = 45, live = 10) }, mostMissing = 1)
    @Test fun growingBacklog() = measures("growing", listOf(Connection(backlog = 14, live = 10), Connection(backlog = 60, live = 10), Connection(backlog = 60, live = 10)))

    // One real channel, joined 0, 2, 20 and 40 s after it was left.
    @Test fun measuredBacklogs() = measures("measured", listOf(28 to 33, 1 to 27, 21 to 31, 17 to 31).map { (backlog, live) -> Connection(backlog, live) })

    @Test fun restartedClock() = measures("restarted", List(3) { Connection(backlog = 30, live = 10, clockStart = 1) }, mostMissing = 1)
    @Test fun clockOverItsLastValue() = measures("wrapped", List(3) { Connection(backlog = 30, live = 10) }, clockAhead = 95_443 - 1_030, mostMissing = 1)
    @Test fun encodedAgain() = measures("encoded", List(3) { Connection(backlog = 30, live = 10, encoding = it) }, mostMissing = 1)
    @Test fun onlyOldMedia() = measures("old", listOf(Connection(backlog = 30, live = 10), Connection(backlog = 60, live = -42), Connection(backlog = 30, live = 10)))
    @Test fun clockJumpsInsideAConnection() = measures("jump", List(3) { Connection(backlog = 30, live = 20, clockStart = 1 + it * 300, jump = 11) }, mostMissing = 1)

    // The app's own work takes real time, so the clock doesn't run faster than that here.
    private fun reconnects() {
        val before = state.playback
        val until = System.currentTimeMillis() + 40_000
        while (state.playback.let { it == null || it === before } && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10)); Thread.sleep(10)
        }
    }

    private fun measures(name: String, connections: List<Connection>, clockAhead: Int = 0, mostMissing: Int? = null) = LiveEdgeServer(connections, clockAhead).use { server ->
        tunesTo({ server.address }) {
            val jumps = mutableListOf<Jump>()
            var seen = 0
            var last: Int? = null
            fun listen(): Boolean {
                val all = heard.all()
                all.drop(seen).forEach { second -> last?.let { if (second - it !in 0..1) jumps += Jump(server.clock, second - it) }; last = second }
                seen = all.size
                return server.opened.snapshot().let { it.size >= connections.size && (last ?: 0) in it.last().from + 3..it.last().until }
            }
            fun pause(until: Long) = listen() || state.liveReconnecting || System.currentTimeMillis() > until
            fun piece() = (System.currentTimeMillis() + 12_000).let { until -> { pause(until) } }
            viewer.clockMillis = { server.clock }
            watches(stepMillis = 100, piece())
            while (!listen()) if (state.liveReconnecting) { reconnects(); watches(stepMillis = 100, piece()) } else watchesOn(stepMillis = 100, piece())
            println("LIVEJUMP $name opened=${server.opened.snapshot()} sessions=${opened.size} jumps=$jumps")
            assertEquals(emptyList(), jumps.filter { it.seconds < 0 }, name)
            if (mostMissing != null) assertEquals(emptyList(), jumps.filter { it.seconds > 1 + mostMissing }, name)
        }
    }
}
