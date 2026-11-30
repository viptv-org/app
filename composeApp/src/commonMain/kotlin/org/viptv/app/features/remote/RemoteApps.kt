package org.viptv.app.features.remote

import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.DrawableResource
import org.viptv.app.resources.Res
import org.viptv.app.resources.app_disney
import org.viptv.app.resources.app_hulu
import org.viptv.app.resources.app_max
import org.viptv.app.resources.app_netflix
import org.viptv.app.resources.app_plex
import org.viptv.app.resources.app_prime
import org.viptv.app.resources.app_tubi
import org.viptv.app.resources.app_youtube

internal data class RemoteAppPayload(val appId: String, val nameSpace: Int)

internal data class RemoteApp(
    val label: String,
    val payload: RemoteAppPayload,
    val icon: DrawableResource? = null,
    val byChipset: Map<String, RemoteAppPayload> = emptyMap(),
) {
    fun payloadFor(chipset: String?): RemoteAppPayload = chipset?.let { byChipset[it] } ?: payload
}

// Launch payloads from Vizio's public app_availability catalog. Prime Video is the one app in
// this list whose payload changes by chipset: the MT558x cast cores launch it in namespace 3.
private val primeByChipset = listOf("MT5583", "MT5586", "MT5691", "MT5695")
    .associateWith { RemoteAppPayload("3", 3) }

internal val remoteApps = listOf(
    RemoteApp("Netflix", RemoteAppPayload("1", 3), Res.drawable.app_netflix),
    RemoteApp("YouTube", RemoteAppPayload("1", 5), Res.drawable.app_youtube),
    RemoteApp("Prime", RemoteAppPayload("4", 2), Res.drawable.app_prime, primeByChipset),
    RemoteApp("Disney+", RemoteAppPayload("75", 2), Res.drawable.app_disney),
    RemoteApp("Hulu", RemoteAppPayload("3", 2), Res.drawable.app_hulu),
    RemoteApp("Max", RemoteAppPayload("128", 2), Res.drawable.app_max),
    RemoteApp("Tubi", RemoteAppPayload("61", 2), Res.drawable.app_tubi),
    RemoteApp("Plex", RemoteAppPayload("9", 2), Res.drawable.app_plex),
)

internal val remoteJson = Json { ignoreUnknownKeys = true }
