package org.viptv.app.features.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import coil3.PlatformContext
import java.net.Inet4Address
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.smartcast.MdnsDiscovery
import org.viptv.app.smartcast.NativeSmartCast
import org.viptv.app.smartcast.SmartCastClient
import org.viptv.app.smartcast.SmartCastDiscovery
import org.viptv.app.smartcast.SmartCastTokenStore
import org.viptv.app.smartcast.SsdpDiscovery
import org.viptv.app.smartcast.refreshSmartCastTv
import org.viptv.app.smartcast.relocateSmartCastTv
import org.viptv.app.smartcast.smartCastDeviceId
import org.viptv.app.smartcast.smartCastDeviceName
import org.viptv.engine.wire.VizioPairingChallenge

internal actual fun vizioSetupEngine(context: PlatformContext): VizioSetupEngine? = AndroidVizioSetupEngine(context)

internal class AndroidVizioSetupEngine(
    private val context: Context,
    private val injectedDiscovery: SmartCastDiscovery? = null,
    private val ssdp: SsdpDiscovery = SsdpDiscovery(),
    private val mdns: MdnsDiscovery = MdnsDiscovery(context),
) : VizioSetupEngine {
    private val tokens = SmartCastTokenStore(context)
    private val deviceId = smartCastDeviceId(context)
    private val native = NativeSmartCast
    private val discovery = injectedDiscovery
        ?: SmartCastDiscovery(native, SmartCastDiscovery.defaultProbe(native)) { fastHosts() }

    override suspend fun search(limit: Int, onResult: (VizioTv) -> Unit) {
        val wifi = wifiNetwork() ?: throw VizioNoLocalNetwork()
        if (localNetworkDenied()) throw VizioNoAccess()
        discovery.search(wifi.subnet, limit) { onResult(it) }
    }

    override suspend fun probe(origin: String): VizioTv? {
        if (localSubnet() != null && localNetworkDenied()) throw VizioNoAccess()
        return discovery.probe(origin)
    }

    override suspend fun refresh(tv: VizioTv): VizioTv? {
        if (localSubnet() != null && localNetworkDenied()) throw VizioNoAccess()
        return refreshSmartCastTv(
            tv, tokens,
            connect = { tvOrigin, credentials -> SmartCastClient.create(tvOrigin, deviceId, smartCastDeviceName, credentials) },
            deviceName = native::deviceinfoName,
        )
    }

    override suspend fun beginPair(tv: VizioTv): VizioPairStart = withContext(Dispatchers.IO) {
        val client = SmartCastClient.create(tv.origin, deviceId, smartCastDeviceName, tokens, pinCertificate = false)
        try { vizioStartResult(client.run("beginPair")) } finally { client.close() }
    }

    override suspend fun finishPair(tv: VizioTv, challenge: VizioPairingChallenge, pin: String): VizioPairResult =
        withContext(Dispatchers.IO) {
            val client = SmartCastClient.create(tv.origin, deviceId, smartCastDeviceName, tokens, pinCertificate = false)
            try {
                val input = buildJsonObject {
                    put("challengeType", challenge.challengeType)
                    put("token", challenge.token)
                    put("pin", pin)
                }
                val output = client.run("finishPair", input)
                vizioFinishResult(output.kind, output.error?.kind)
            } finally { client.close() }
        }

    override suspend fun cancelPair(tv: VizioTv) {
        withContext(Dispatchers.IO) {
            val client = SmartCastClient.create(tv.origin, deviceId, smartCastDeviceName, tokens, pinCertificate = false)
            try { client.run("cancelPair") } finally { client.close() }
        }
    }

    override suspend fun unpair(tv: VizioTv) {
        withContext(Dispatchers.IO) {
            val client = SmartCastClient.create(tv.origin, deviceId, smartCastDeviceName, tokens)
            try { client.unpair() } finally { client.close() }
        }
    }

    override suspend fun relocate(tv: VizioTv, moved: (VizioTv) -> Boolean): Boolean = relocateSmartCastTv(
        tv, tokens,
        connect = { tvOrigin, credentials -> SmartCastClient.create(tvOrigin, deviceId, smartCastDeviceName, credentials) },
        search = { onResult -> search(vizioSearchLimit, onResult) },
        moved = moved,
    )

    override fun openLocalNetworkSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private fun localNetworkDenied(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return false
        return context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
    }

    private fun localSubnet(): String? = wifiNetwork()?.subnet

    private suspend fun fastHosts(): List<String> = coroutineScope {
        val ssdpTask = async { ssdpHosts() }
        val mdnsTask = async { mdns.hosts() }
        (ssdpTask.await() + mdnsTask.await()).distinct()
    }

    private suspend fun ssdpHosts(): List<String> {
        val wifi = wifiNetwork() ?: return emptyList()
        return ssdp.hosts("${wifi.subnet}.255") { socket -> wifi.network.bindSocket(socket) }
    }

    private class WifiLink(val network: Network, val subnet: String)

    private fun wifiNetwork(): WifiLink? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = connectivity.allNetworks.firstOrNull {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return null
        val address = connectivity.getLinkProperties(network)?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress ?: return null
        return WifiLink(network, address.substringBeforeLast('.'))
    }
}