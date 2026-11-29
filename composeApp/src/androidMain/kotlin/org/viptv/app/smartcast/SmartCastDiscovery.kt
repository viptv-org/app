package org.viptv.app.smartcast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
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
                probe.deviceInfo(origin)?.let { body ->
                    native.deviceinfoName(body)?.let { VizioTv(it, SmartCastTransport.canonicalOrigin(origin)) }
                }
            }
        }
    }
}
