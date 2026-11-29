package org.viptv.app.features.remote

import kotlinx.serialization.json.Json

internal data class RemoteApp(val label: String, val appId: String, val nameSpace: Int)

// SmartCast app configs from the public catalog; the namespace/id pair belongs to the app, not the TV.
internal val remoteApps = listOf(
    RemoteApp("Netflix", "1", 3),
    RemoteApp("YouTube", "1", 5),
    RemoteApp("Prime", "4", 2),
    RemoteApp("Disney+", "75", 2),
    RemoteApp("Hulu", "3", 2),
    RemoteApp("Max", "128", 2),
    RemoteApp("Tubi", "61", 2),
    RemoteApp("Plex", "9", 2),
)

internal val remoteJson = Json { ignoreUnknownKeys = true }
