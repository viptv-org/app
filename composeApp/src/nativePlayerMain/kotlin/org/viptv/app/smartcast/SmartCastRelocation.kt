package org.viptv.app.smartcast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import org.viptv.app.features.settings.VizioTv
import org.viptv.engine.wire.VizioControllerOutputKind

private const val relocationTimeoutMillis = 12_000L

internal suspend fun relocateSmartCastTv(
    tv: VizioTv,
    tokens: SmartCastCredentialStore,
    connect: (tvOrigin: String, credentials: SmartCastCredentialStore) -> SmartCastClient,
    search: suspend (onResult: (VizioTv) -> Unit) -> Unit,
    moved: (VizioTv) -> Boolean,
): Boolean {
    val credentials = withContext(Dispatchers.IO) { carriedCredentials(tv.origin, tokens) } ?: return false
    val found = withTimeoutOrNull(relocationTimeoutMillis) {
        firstMatch(search) { candidate ->
            withContext(Dispatchers.IO) {
                val client = connect(candidate.origin, credentials)
                try {
                    answersAsPaired(client)
                } finally {
                    client.close()
                }
            }
        }
    } ?: return false
    if (found.origin == tv.origin) return moved(found)
    return withContext(NonCancellable) {
        withContext(Dispatchers.IO) {
            tokens.saveToken(found.origin, credentials.token)
            tokens.saveCertificatePin(found.origin, credentials.pin)
        }
        val kept = moved(found)
        withContext(Dispatchers.IO) { tokens.clear(if (kept) tv.origin else found.origin) }
        kept
    }
}

internal suspend fun refreshSmartCastTv(
    tv: VizioTv,
    tokens: SmartCastCredentialStore,
    connect: (tvOrigin: String, credentials: SmartCastCredentialStore) -> SmartCastClient,
    deviceName: (String) -> String?,
): VizioTv? {
    val credentials = withContext(Dispatchers.IO) { carriedCredentials(tv.origin, tokens) } ?: return null
    val client = connect(tv.origin, credentials)
    val body = try {
        if (!answersAsPaired(client)) return null
        val info = client.run("deviceInfo")
        if (info.kind != VizioControllerOutputKind.COMPLETE) return null
        info.result?.let { JsonObject(it).toString() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } finally {
        client.close()
    } ?: return null
    return smartCastTvFromDeviceInfo(tv.origin, body, deviceName)
}

private fun carriedCredentials(origin: String, tokens: SmartCastCredentialStore): CarriedCredentials? {
    val token = tokens.loadToken(origin)
    val pin = tokens.loadCertificatePin(origin)
    return if (token == null || pin == null) null else CarriedCredentials(token, pin)
}

private suspend fun firstMatch(
    search: suspend (onResult: (VizioTv) -> Unit) -> Unit,
    matches: suspend (VizioTv) -> Boolean,
): VizioTv? = coroutineScope {
    val match = CompletableDeferred<VizioTv?>()
    val looking = launch {
        coroutineScope { search { candidate -> launch { if (matches(candidate)) match.complete(candidate) } } }
        match.complete(null)
    }
    match.await().also { looking.cancel() }
}

private suspend fun answersAsPaired(client: SmartCastClient): Boolean =
    client.run("pingAuth").kind == VizioControllerOutputKind.COMPLETE

private class CarriedCredentials(val token: String, val pin: String) : SmartCastCredentialStore {
    override fun loadToken(tvOrigin: String) = token
    override fun loadCertificatePin(tvOrigin: String) = pin
    override fun saveToken(tvOrigin: String, token: String) = Unit
    override fun saveCertificatePin(tvOrigin: String, pin: String) = Unit
    override fun clear(tvOrigin: String) = Unit
}
