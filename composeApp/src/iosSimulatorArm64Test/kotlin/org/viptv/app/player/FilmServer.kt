@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.viptv.app.player

import kotlin.concurrent.Volatile
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSThread
import platform.posix.*

internal class FilmServer(private val film: ByteArray, @Volatile var silentFrom: Int = film.size, private val pieceMicros: UInt = 0u) : AutoCloseable {
    private val listener = socket(AF_INET, SOCK_STREAM, 0)
    @Volatile private var closed = false
    val address: String

    init {
        address = memScoped {
            val size = sizeOf<sockaddr_in>().convert<socklen_t>()
            val place = alloc<sockaddr_in>().apply { sin_family = AF_INET.convert(); sin_addr.s_addr = LOOPBACK; sin_port = 0u }
            check(bind(listener, place.ptr.reinterpret(), size) == 0 && listen(listener, 16) == 0)
            check(getsockname(listener, place.ptr.reinterpret(), alloc<socklen_tVar>().apply { value = size }.ptr) == 0)
            val port = place.sin_port.toInt()
            "http://127.0.0.1:${(port and 0xFF shl 8) or (port shr 8)}/film.mp4"
        }
        NSThread.detachNewThreadWithBlock {
            while (!closed) accept(listener, null, null).let { if (it >= 0) NSThread.detachNewThreadWithBlock { answer(it) } }
        }
    }

    private fun answer(viewer: Int) {
        memScoped { setsockopt(viewer, SOL_SOCKET, SO_NOSIGPIPE, alloc<kotlinx.cinterop.IntVar>().apply { value = 1 }.ptr, sizeOf<kotlinx.cinterop.IntVar>().convert()) }
        val asked = Regex("(?i)range: bytes=(\\d+)-(\\d*)").find(request(viewer))?.groupValues
        val first = asked?.get(1)?.toInt() ?: 0
        val last = asked?.get(2)?.toIntOrNull()?.coerceAtMost(film.size - 1) ?: (film.size - 1)
        val status = if (asked == null) "200 OK" else "206 Partial Content\r\nContent-Range: bytes $first-$last/${film.size}"
        var open = send(viewer, "HTTP/1.1 $status\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\nContent-Length: ${last - first + 1}\r\nConnection: close\r\n\r\n".encodeToByteArray())
        var at = first
        while (open && at <= last && !closed) {
            if (at >= silentFrom) { usleep(20_000u); continue }
            val end = minOf(at + PIECE, last + 1, maxOf(silentFrom, at + 1))
            open = send(viewer, film.copyOfRange(at, end))
            at = end
            usleep(pieceMicros)
        }
        close(viewer)
    }

    private fun request(viewer: Int): String {
        val text = StringBuilder()
        val buffer = ByteArray(PIECE)
        while ("\r\n\r\n" !in text) {
            val read = buffer.usePinned { recv(viewer, it.addressOf(0), buffer.size.convert(), 0) }.toInt()
            if (read <= 0) break
            text.append(buffer.decodeToString(0, read))
        }
        return text.toString()
    }

    private fun send(viewer: Int, content: ByteArray): Boolean = content.usePinned {
        var sent = 0
        while (sent < content.size) {
            val written = send(viewer, it.addressOf(sent), (content.size - sent).convert(), 0).toInt()
            if (written <= 0) return false
            sent += written
        }
        true
    }

    override fun close() { closed = true; close(listener) }
}

private const val LOOPBACK = 0x0100007Fu
private const val PIECE = 16_384
