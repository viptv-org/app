package org.viptv.app.player

import android.os.SystemClock
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import org.viptv.app.RecordedList

// What one connection brings: media from before the live edge at once, then live media until the server closes it.
// It brings only old media when `live` is negative. The clock of its live media can jump ahead.
internal class Connection(val backlog: Int, val live: Int, val clockStart: Int? = null, val encoding: Int = 0, val jump: Int = 0)

// A channel whose live edge moves with the player's clock.
internal class LiveEdgeServer(private val connections: List<Connection>, private val clockAhead: Int = 0) : AutoCloseable {
    private val workers = Executors.newCachedThreadPool()
    private val began = SystemClock.elapsedRealtime()
    val opened = RecordedList<Opened>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        executor = workers
        createContext("/") { exchange -> runCatching { exchange.answer() } }
        start()
    }
    val address get() = "http://127.0.0.1:${server.address.port}/channel.ts"
    val clock get() = SystemClock.elapsedRealtime() - began
    private val edge get() = FIRST_EDGE + (clock / 1_000).toInt()

    internal data class Opened(val atMillis: Long, val from: Int, val until: Int)

    private fun HttpExchange.answer() {
        val from = edge
        val connection = synchronized(opened) {
            connections[minOf(opened.snapshot().size, connections.lastIndex)].also { opened += Opened(clock, from - it.backlog, from + it.live) }
        }
        sendResponseHeaders(200, 0)
        responseBody.use { body ->
            val first = from - connection.backlog
            val shift = connection.clockStart?.let { it - TransportStreamFile.FIRST_SECOND - first } ?: clockAhead
            body.write(TransportStreamFile.steady(first until from + minOf(0, connection.live), shift, connection.encoding)); body.flush()
            var sent = from
            while (sent < from + connection.live) {
                val until = minOf(edge, from + connection.live)
                if (until > sent) { body.write(TransportStreamFile.steady(sent until until, shift + connection.jump, connection.encoding)); body.flush(); sent = until } else Thread.sleep(2)
            }
        }
    }

    override fun close() { server.stop(0); workers.shutdownNow() }
}

private const val FIRST_EDGE = 1_000
