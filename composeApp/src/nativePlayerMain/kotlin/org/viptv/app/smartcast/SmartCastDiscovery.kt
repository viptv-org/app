package org.viptv.app.smartcast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.viptv.app.features.settings.VizioTv

private const val scanConcurrency = 64
private const val responderConcurrency = 8
private const val modernPort = 7345
private const val legacyPort = 9000

class SmartCastDiscovery(
    private val native: SmartCastNative,
    private val probeOrigin: suspend (String) -> VizioTv?,
    private val responders: suspend () -> List<String> = { emptyList() },
) {
    constructor(native: SmartCastNative) : this(native, defaultProbe(native))

    suspend fun search(subnet: String, resultLimit: Int = 16, onResult: (VizioTv) -> Unit = {}): List<VizioTv> {
        val candidates = (native.discoveryCandidates(subnet) as? VizioCandidatesResult.Ok)?.candidates ?: return emptyList()
        val found = mutableListOf<VizioTv>()
        val seen = mutableSetOf<String>()
        val publisher = Mutex()
        suspend fun publish(host: String, tv: VizioTv?) {
            if (tv == null) return
            publisher.withLock {
                if (seen.add(host) && found.size < resultLimit) {
                    found += tv
                    onResult(tv)
                }
            }
        }
        coroutineScope {
            launch {
                val hosts = try {
                    responders()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                val permits = Semaphore(responderConcurrency)
                for (host in hosts.distinct()) launch {
                    permits.withPermit { publish(host, probeHost(host)) }
                }
            }
            val permits = Semaphore(scanConcurrency)
            for (candidate in candidates.sortedBy { it.port != modernPort }) launch {
                permits.withPermit {
                    publish(candidate.host.substringBefore(':'), probeQuietly("https://${candidate.host}"))
                }
            }
        }
        return found
    }

    suspend fun probe(origin: String): VizioTv? = probeOrigin(SmartCastTransport.canonicalOrigin(origin))

    private suspend fun probeHost(host: String): VizioTv? =
        probeQuietly("https://$host") ?: probeQuietly("https://$host:$legacyPort")

    private suspend fun probeQuietly(origin: String): VizioTv? = try {
        probeOrigin(origin)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    companion object {
        fun defaultProbe(native: SmartCastNative): suspend (String) -> VizioTv? {
            val probe by lazy { SmartCastProbe() }
            return { origin ->
                probe.deviceInfo(origin)?.let { body -> smartCastTvFromDeviceInfo(origin, body, native::deviceinfoName) }
            }
        }
    }
}

internal fun smartCastTvFromDeviceInfo(origin: String, body: String, deviceName: (String) -> String?): VizioTv? {
    val details = smartCastDeviceInfo(body)
    if (details.audio) return null
    val name = deviceName(body) ?: return null
    return VizioTv(name, SmartCastTransport.canonicalOrigin(origin), details.model, details.chipset)
}

internal data class SmartCastDeviceInfo(val model: String?, val chipset: String?, val audio: Boolean)

// Speakers and Crave units advertise the same service and answer deviceinfo; only
// firmware that calls itself an audio device is excluded, so a TV without the
// field still lists.
internal fun smartCastDeviceInfo(body: String): SmartCastDeviceInfo = runCatching {
    val root = smartCastJson.parseToJsonElement(body).jsonObject
    val item = (root["ITEMS"] as? JsonArray)?.firstOrNull() as? JsonObject ?: (root["ITEM"] as? JsonObject)
    val value = item?.get("VALUE") as? JsonObject
    val binaries = value?.get("BINARIES") as? JsonObject
    val chipset = binaries?.values
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.mapNotNull { Regex("(?i)mtk?(\\d{4})").find(it)?.groupValues?.get(1) }
        ?.firstOrNull()
        ?.let { "MT$it" }
    SmartCastDeviceInfo(
        model = (value?.get("MODEL_NAME") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty),
        chipset = chipset,
        audio = (value?.get("SETTINGS_ROOT") as? JsonPrimitive)?.contentOrNull == "audio_settings",
    )
}.getOrDefault(SmartCastDeviceInfo(null, null, false))
