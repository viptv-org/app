package org.viptv.app.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal class AndroidNetworkState(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val kindFlow = MutableStateFlow(DownloadNetwork.None)
    private val validatedFlow = MutableStateFlow(false)
    val kind: StateFlow<DownloadNetwork> get() = kindFlow
    val validated: StateFlow<Boolean> get() = validatedFlow

    init {
        refresh()
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = publish(capabilities)
            override fun onLost(network: Network) = publish(null)
        })
        manager.registerNetworkCallback(NetworkRequest.Builder().build(), object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refresh()
            override fun onLost(network: Network) = refresh()
        })
    }

    private fun refresh() = publish(manager.activeNetwork?.let(::capabilities))

    private fun capabilities(network: Network): NetworkCapabilities? = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()

    private fun publish(default: NetworkCapabilities?) {
        val carriers = carriers(default)
        validatedFlow.value = carriers.isNotEmpty() && (carriers + listOfNotNull(default)).any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
        kindFlow.value = when {
            carriers.isEmpty() -> DownloadNetwork.None
            carriers.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) } -> DownloadNetwork.Unmetered
            else -> DownloadNetwork.Metered
        }
    }

    private fun carriers(default: NetworkCapabilities?): List<NetworkCapabilities> = when {
        default == null -> emptyList()
        default.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> manager.allNetworks.mapNotNull(::capabilities)
            .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        default.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> listOf(default)
        else -> emptyList()
    }
}
