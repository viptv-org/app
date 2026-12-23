package org.viptv.app.features.settings

import coil3.PlatformContext
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.viptv.app.smartcast.DesktopSmartCastTokenStore
import org.viptv.app.smartcast.NativeSmartCast
import org.viptv.app.smartcast.SmartCastClient
import org.viptv.app.smartcast.SmartCastCredentialStore
import org.viptv.app.smartcast.SmartCastDiscovery
import org.viptv.app.smartcast.SsdpDiscovery
import org.viptv.app.smartcast.desktopSmartCastDeviceId
import org.viptv.app.smartcast.desktopSmartCastDeviceName
import org.viptv.app.smartcast.refreshSmartCastTv
import org.viptv.app.smartcast.relocateSmartCastTv
import org.viptv.engine.wire.VizioPairingChallenge

internal actual fun vizioSetupEngine(context: PlatformContext): VizioSetupEngine? = DesktopVizioSetupEngine()

internal data class DesktopInterfaceAddress(val name: String, val hostAddress: String)

private val virtualInterfacePrefixes = listOf(
    "docker", "br-", "veth", "virbr", "lxc", "lxd", "podman", "cni", "flannel",
    "tun", "tap", "utun", "wg", "tailscale", "zt", "vboxnet", "vmnet", "wsl",
)

internal fun desktopLocalSubnets(interfaces: Sequence<DesktopInterfaceAddress>): List<String> {
    val primary = LinkedHashSet<String>()
    val fallback = LinkedHashSet<String>()
    for (entry in interfaces) {
        val subnet = privateIpv4Subnet(entry.hostAddress) ?: continue
        val lower = entry.name.lowercase()
        if (virtualInterfacePrefixes.any { lower.startsWith(it) }) fallback += subnet
        else primary += subnet
    }
    return if (primary.isNotEmpty()) primary.toList() else fallback.toList()
}

private fun privateIpv4Subnet(hostAddress: String): String? {
    val octets = hostAddress.split('.')
    if (octets.size != 4) return null
    val parts = octets.map { it.toIntOrNull() ?: return null }
    if (parts.any { it !in 0..255 }) return null
    val a = parts[0]
    val b = parts[1]
    val isPrivate = a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    if (!isPrivate) return null
    return "${parts[0]}.${parts[1]}.${parts[2]}"
}

private fun activeDesktopInterfaces(): Sequence<DesktopInterfaceAddress> =
    runCatching { NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty() }
        .getOrDefault(emptySequence())
        .filter { iface ->
            runCatching { iface.isUp && !iface.isLoopback && !iface.isPointToPoint && !iface.isVirtual }.getOrDefault(false)
        }
        .flatMap { iface ->
            val name = iface.name.orEmpty()
            iface.inetAddresses.asSequence()
                .filterIsInstance<Inet4Address>()
                .filter { addr -> !addr.isLoopbackAddress && !addr.isLinkLocalAddress && addr.isSiteLocalAddress }
                .map { addr -> DesktopInterfaceAddress(name, addr.hostAddress) }
        }

internal class DesktopVizioSetupEngine(
    private val injectedDiscovery: SmartCastDiscovery? = null,
    private val ssdp: SsdpDiscovery = SsdpDiscovery(),
    private val localSubnets: () -> List<String> = { desktopLocalSubnets(activeDesktopInterfaces()) },
    private val tokens: SmartCastCredentialStore = DesktopSmartCastTokenStore(),
    private val deviceIdProvider: () -> String = { desktopSmartCastDeviceId() },
    private val clientFactory: (tvOrigin: String, deviceId: String, deviceName: String, tokenStore: SmartCastCredentialStore, pinCertificate: Boolean) -> SmartCastClient =
        { tvOrigin, deviceId, deviceName, tokenStore, pinCertificate ->
            SmartCastClient.create(tvOrigin, deviceId, deviceName, tokenStore, pinCertificate = pinCertificate)
        },
) : VizioSetupEngine {
    private val deviceId by lazy(deviceIdProvider)
    private val native = NativeSmartCast
    private val discovery by lazy {
        injectedDiscovery ?: SmartCastDiscovery(native, SmartCastDiscovery.defaultProbe(native)) { ssdpHosts() }
    }

    override suspend fun search(limit: Int, onResult: (VizioTv) -> Unit) {
        val subnets = localSubnets()
        if (subnets.isEmpty()) throw VizioNoLocalNetwork()
        val seen = mutableSetOf<String>()
        var remaining = limit
        for (subnet in subnets) {
            if (remaining <= 0) break
            discovery.search(subnet, remaining) { tv ->
                if (seen.add(tv.origin) && remaining > 0) {
                    remaining--
                    onResult(tv)
                }
            }
        }
    }

    override suspend fun probe(origin: String): VizioTv? = discovery.probe(origin)

    override suspend fun refresh(tv: VizioTv): VizioTv? = refreshSmartCastTv(
        tv, tokens,
        connect = { tvOrigin, credentials -> clientFactory(tvOrigin, deviceId, desktopSmartCastDeviceName, credentials, true) },
        deviceName = native::deviceinfoName,
    )

    override suspend fun beginPair(tv: VizioTv): VizioPairStart = withContext(Dispatchers.IO) {
        val client = clientFactory(tv.origin, deviceId, desktopSmartCastDeviceName, tokens, false)
        try {
            vizioStartResult(client.run("beginPair"))
        } finally {
            client.close()
        }
    }

    override suspend fun finishPair(tv: VizioTv, challenge: VizioPairingChallenge, pin: String): VizioPairResult =
        withContext(Dispatchers.IO) {
            val client = clientFactory(tv.origin, deviceId, desktopSmartCastDeviceName, tokens, false)
            try {
                val input = buildJsonObject {
                    put("challengeType", challenge.challengeType)
                    put("token", challenge.token)
                    put("pin", pin)
                }
                val output = client.run("finishPair", input)
                vizioFinishResult(output.kind, output.error?.kind)
            } finally {
                client.close()
            }
        }

    override suspend fun cancelPair(tv: VizioTv) {
        withContext(Dispatchers.IO) {
            val client = clientFactory(tv.origin, deviceId, desktopSmartCastDeviceName, tokens, false)
            try {
                client.run("cancelPair")
            } finally {
                client.close()
            }
        }
    }

    override suspend fun unpair(tv: VizioTv) {
        withContext(Dispatchers.IO) {
            val client = clientFactory(tv.origin, deviceId, desktopSmartCastDeviceName, tokens, true)
            try {
                client.unpair()
            } finally {
                client.close()
            }
        }
    }

    override suspend fun relocate(tv: VizioTv, moved: (VizioTv) -> Boolean): Boolean = relocateSmartCastTv(
        tv, tokens,
        connect = { tvOrigin, credentials -> clientFactory(tvOrigin, deviceId, desktopSmartCastDeviceName, credentials, true) },
        search = { onResult -> search(vizioSearchLimit, onResult) },
        moved = moved,
    )

    private suspend fun ssdpHosts(): List<String> = coroutineScope {
        val subnets = localSubnets()
        if (subnets.isEmpty()) return@coroutineScope emptyList()
        subnets.map { subnet -> async { ssdp.hosts("$subnet.255") } }
            .flatMap { it.await() }
            .distinct()
    }
}
