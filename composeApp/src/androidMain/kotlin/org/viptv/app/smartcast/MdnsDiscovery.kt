package org.viptv.app.smartcast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val vizioCastService = "_viziocast._tcp"
private const val resolveSpacingMillis = 350L

// Every SmartCast TV and speaker advertises this service, and it is the only
// discovery the official app uses; SSDP is not implemented there.
internal class MdnsDiscovery(
    private val context: Context,
    private val timeoutMillis: Long = 1_500,
) {
    suspend fun hosts(): List<String> = withContext(Dispatchers.IO) {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return@withContext emptyList()
        val lock = runCatching {
            context.getSystemService(WifiManager::class.java)
                ?.createMulticastLock("viptv-vizio-discovery")
                ?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        val found = Collections.synchronizedSet(LinkedHashSet<String>())
        val pending = LinkedBlockingQueue<NsdServiceInfo>()
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                serviceInfo.host?.hostAddress?.let(found::add)
            }
        }
        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                pending.offer(service)
            }
        }
        val resolver = launch {
            while (isActive) {
                val service = pending.poll(200, TimeUnit.MILLISECONDS) ?: continue
                runCatching { nsd.resolveService(service, resolveListener) }
                delay(resolveSpacingMillis)
            }
        }
        try {
            nsd.discoverServices(vizioCastService, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            delay(timeoutMillis)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        } finally {
            resolver.cancel()
            runCatching { nsd.stopServiceDiscovery(discoveryListener) }
            runCatching { lock?.release() }
        }
        synchronized(found) { found.toList() }
    }
}
