package org.viptv.app.player

import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import org.junit.Test
import org.robolectric.annotation.Config

@UnstableApi
@Config(shadows = [PacedSound::class])
class LiveJumpTest : ChannelTest() {
    private val heard = HeardSeconds()

    private data class Jump(val atMillis: Long, val seconds: Int)

    @Test fun steadyBacklog() = measures("steady", List(6) { Connection(backlog = 45, live = 10) })
    @Test fun changingBacklog() = measures("changing", listOf(45, 60, 45, 50, 60, 45).map { Connection(backlog = it, live = 10) })

    private fun measures(name: String, connections: List<Connection>) = LiveEdgeServer(connections).use { server ->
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
            watches(stepMillis = 100, piece())
            while (!listen()) if (state.liveReconnecting) watches(stepMillis = 100, piece()) else watchesOn(stepMillis = 100, piece())
            println("LIVEJUMP $name opened=${server.opened.snapshot()} sessions=${opened.size}")
            println("LIVEJUMP $name jumps=$jumps")
            assertEquals(emptyList(), jumps.filter { it.seconds < 0 }, name)
        }
    }
}
