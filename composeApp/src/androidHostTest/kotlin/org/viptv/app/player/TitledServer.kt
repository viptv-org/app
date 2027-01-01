package org.viptv.app.player

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

// Puts a title between the media, like an internet radio server. HttpServer would change the header's name, which Media3 then doesn't find here.
internal class TitledServer(content: ByteArray, every: Int) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val head = "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nicy-metaint: $every\r\nConnection: close\r\n\r\n".encodeToByteArray()
    private val title = byteArrayOf(1) + "StreamTitle='a';".encodeToByteArray()
    private val body = content.asList().chunked(every).map { if (it.size < every) it.toByteArray() else it.toByteArray() + title }.joined()

    val address get() = "http://127.0.0.1:${socket.localPort}/channel.ts"

    init { thread(isDaemon = true) { runCatching { while (true) answer() } } }

    private fun answer() = socket.accept().use { viewer ->
        val asked = viewer.getInputStream().bufferedReader()
        while (!asked.readLine().isNullOrEmpty()) Unit
        runCatching { viewer.getOutputStream().apply { write(head); write(body); flush() } }
    }

    override fun close() = socket.close()
}
