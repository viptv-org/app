package org.viptv.app.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal class LiveAnswer(val parts: List<ByteArray>, val quietMillis: Long = 0, val sized: Boolean = false, val status: Int = 200,
    val held: CountDownLatch? = null, val breaks: Boolean = false)

internal fun live(vararg parts: ByteArray, quietMillis: Long = 0) = LiveAnswer(parts.toList(), quietMillis)
internal fun sized(content: ByteArray) = LiveAnswer(listOf(content), sized = true)
internal fun broken(content: ByteArray) = LiveAnswer(listOf(content), breaks = true)
internal fun refused(status: Int) = LiveAnswer(emptyList(), status = status)

// Answers each connection with the next answer, and every later one with the last.
internal class LiveServer(private val answers: List<LiveAnswer>) : AutoCloseable {
    private val workers = Executors.newCachedThreadPool()
    private val count = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        executor = workers
        createContext("/") { it.answer(answers[minOf(count.getAndIncrement(), answers.lastIndex)]) }
        start()
    }

    val connections get() = count.get()
    val address get() = "http://127.0.0.1:${server.address.port}/channel.ts"

    private fun HttpExchange.answer(answer: LiveAnswer) {
        if (answer.status != 200) { sendResponseHeaders(answer.status, -1); close(); return }
        answer.held?.await()
        sendResponseHeaders(200, if (answer.sized) answer.parts.sumOf { it.size }.toLong() else 0)
        if (answer.breaks) { responseBody.write(answer.parts.single()); responseBody.flush(); error("broken off") }
        // The player closes a connection it no longer needs in the middle of an answer.
        runCatching {
            responseBody.use { body ->
                answer.parts.forEachIndexed { index, part ->
                    if (index > 0) { body.flush(); Thread.sleep(answer.quietMillis) }
                    body.writePieces(part, 0, part.size)
                }
            }
        }
    }

    override fun close() { server.stop(0); workers.shutdownNow() }
}
