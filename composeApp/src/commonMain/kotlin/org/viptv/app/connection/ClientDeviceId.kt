package org.viptv.app.connection

import kotlinx.atomicfu.atomic
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal interface InstallationIdStore {
    fun read(): String?
    fun write(value: String)
}

internal expect fun installationIdStore(): InstallationIdStore

internal fun isClientDeviceId(value: String): Boolean = value.length in 8..128 &&
    value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_.:" }

@OptIn(ExperimentalUuidApi::class)
internal fun newClientDeviceId(): String = Uuid.random().toString()

internal fun resolveClientDeviceId(store: InstallationIdStore, generate: () -> String = ::newClientDeviceId): String {
    runCatching { store.read() }.getOrNull()?.takeIf(::isClientDeviceId)?.let { return it }
    val created = generate()
    runCatching { store.write(created) }
    return created
}

object ClientDeviceId {
    private val resolved = atomic<String?>(null)

    val value: String get() = resolved.value ?: resolveClientDeviceId(installationIdStore()).let { id ->
        if (resolved.compareAndSet(null, id)) id else resolved.value ?: id
    }
}

internal fun JsonObjectBuilder.putDeviceIdentity(clientDeviceId: String?) {
    put("device_name", deviceDisplayName())
    clientDeviceId?.takeIf(::isClientDeviceId)?.let { put("client_device_id", it) }
}
