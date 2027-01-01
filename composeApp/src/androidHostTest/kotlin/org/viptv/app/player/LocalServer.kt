package org.viptv.app.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

internal class LocalServer(private val files: Map<String, ByteArray>, private val sized: Boolean = true) : AutoCloseable {
    private val workers = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        executor = workers
        createContext("/") { it.answer(files[it.requestURI.path.removePrefix("/")]) }
        start()
    }

    fun address(name: String) = "http://127.0.0.1:${server.address.port}/$name"

    private fun HttpExchange.answer(content: ByteArray?) {
        if (content == null) { sendResponseHeaders(404, -1); close(); return }
        if (!sized) {
            sendResponseHeaders(200, 0)
            runCatching { responseBody.use { it.writePieces(content, 0, content.size) } }
            return
        }
        val range = requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split('-')
        val from = range?.first()?.toInt() ?: 0
        val to = range?.last()?.toIntOrNull() ?: content.lastIndex
        if (range != null) responseHeaders.add("Content-Range", "bytes $from-$to/${content.size}")
        sendResponseHeaders(if (range != null) 206 else 200, to - from + 1L)
        // The player closes a connection it no longer needs in the middle of an answer.
        runCatching { responseBody.use { it.writePieces(content, from, to - from + 1) } }
    }

    override fun close() { server.stop(0); workers.shutdownNow() }
}

// The server copies every write whole, so a long film in one write can fill the heap all tests share.
internal fun OutputStream.writePieces(content: ByteArray, from: Int, count: Int) {
    for (at in from until from + count step PIECE) write(content, at, minOf(PIECE, from + count - at))
}

private const val PIECE = 64 * 1024

internal fun List<ByteArray>.joined(): ByteArray = ByteArrayOutputStream().also { all -> forEach { all.write(it, 0, it.size) } }.toByteArray()
