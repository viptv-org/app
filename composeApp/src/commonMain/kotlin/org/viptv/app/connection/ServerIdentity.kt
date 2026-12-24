package org.viptv.app.connection

import io.ktor.http.Url
import kotlinx.serialization.Serializable

@Serializable
internal data class ServerIdentity(val address: String, val id: String? = null) {
    fun sameServer(other: ServerIdentity): Boolean =
        if (id != null && other.id != null) id == other.id else address == other.address

    companion object {
        val Device = ServerIdentity("device")

        fun of(origin: String, id: String? = null) = ServerIdentity(serverAddress(origin), id?.takeIf(String::isNotBlank))
    }
}

private fun serverAddress(origin: String): String =
    Url(origin).let { it.host.lowercase() + if (it.port == it.protocol.defaultPort) "" else ":${it.port}" }
