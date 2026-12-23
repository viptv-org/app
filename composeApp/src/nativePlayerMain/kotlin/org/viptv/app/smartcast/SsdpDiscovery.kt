package org.viptv.app.smartcast

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ssdpGroup = "239.255.255.250"
private const val ssdpPort = 1900
private const val receiveSliceMillis = 200

// SmartCast TVs answer SSDP, so one multicast search finds a TV on any address of the subnet in a
// second instead of walking all 254 hosts.
internal class SsdpDiscovery(
    private val timeoutMillis: Long = 1_200,
    private val targets: List<String> = listOf(
        "urn:schemas-kinoma-com:device:shell:1",
        "urn:dial-multiscreen-org:service:dial:1",
    ),
) {
    suspend fun hosts(broadcast: String?, bindSocket: ((DatagramSocket) -> Unit)? = null): List<String> = withContext(Dispatchers.IO) {
        val found = LinkedHashSet<String>()
        DatagramSocket().use { socket ->
            socket.soTimeout = receiveSliceMillis
            bindSocket?.let { bind -> runCatching { bind(socket) } }
            socket.broadcast = true
            for (target in targets) send(socket, target, broadcast)
            val deadline = System.nanoTime() + timeoutMillis * 1_000_000
            val buffer = ByteArray(2_048)
            while (System.nanoTime() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
                val reply = String(packet.data, 0, packet.length, Charsets.UTF_8)
                if (isSsdpResponse(reply)) found += packet.address.hostAddress
            }
        }
        found.toList()
    }

    private fun send(socket: DatagramSocket, target: String, broadcast: String?) {
        val message = ssdpSearch(target)
        runCatching {
            socket.send(DatagramPacket(message, message.size, InetAddress.getByName(ssdpGroup), ssdpPort))
        }
        if (broadcast != null) runCatching {
            socket.send(DatagramPacket(message, message.size, InetAddress.getByName(broadcast), ssdpPort))
        }
    }
}

internal fun ssdpSearch(target: String, mx: Int = 1): ByteArray = (
    "M-SEARCH * HTTP/1.1\r\n" +
        "HOST: $ssdpGroup:$ssdpPort\r\n" +
        "MAN: \"ssdp:discover\"\r\n" +
        "ST: $target\r\n" +
        "MX: $mx\r\n\r\n"
    ).toByteArray(Charsets.UTF_8)

internal fun isSsdpResponse(reply: String): Boolean {
    val lines = reply.split("\r\n", "\n")
    if (lines.firstOrNull()?.trim()?.startsWith("HTTP/1.1 200", ignoreCase = true) != true) return false
    return lines.any { line ->
        line.startsWith("ST:", ignoreCase = true) ||
            line.startsWith("USN:", ignoreCase = true) ||
            line.startsWith("LOCATION:", ignoreCase = true)
    }
}
