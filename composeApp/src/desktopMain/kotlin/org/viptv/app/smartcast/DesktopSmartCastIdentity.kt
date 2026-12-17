package org.viptv.app.smartcast

import java.util.UUID
import java.util.prefs.Preferences

internal const val desktopSmartCastDeviceName = "VIPTV desktop"

// Pairing and remote commands share one stable device ID, or a paired token would not match.
internal fun desktopSmartCastDeviceId(
    preferences: Preferences = Preferences.userRoot().node("org/viptv/app/smartcast"),
): String {
    preferences.get("deviceId", null)?.takeIf(String::isNotBlank)?.let { return it }
    val generated = UUID.randomUUID().toString()
    preferences.put("deviceId", generated)
    runCatching { preferences.flush() }
    return generated
}
