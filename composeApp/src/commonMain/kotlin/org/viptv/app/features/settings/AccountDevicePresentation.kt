package org.viptv.app.features.settings

import androidx.compose.ui.graphics.vector.ImageVector
import com.composables.icons.lucide.*
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.format.LocalStamp
import org.viptv.app.format.formatTimeOfDay
import org.viptv.app.format.localStamp
import org.viptv.app.format.monthDay

internal enum class DeviceGlyph { Web, Phone, Tv, Computer, App }

internal data class DevicePlatform(val label: String, val glyph: DeviceGlyph, val defaultName: String)

internal val DeviceGlyph.icon: ImageVector get() = when (this) {
    DeviceGlyph.Web -> Lucide.Globe
    DeviceGlyph.Phone -> Lucide.Smartphone
    DeviceGlyph.Tv -> Lucide.Tv
    DeviceGlyph.Computer -> Lucide.Laptop
    DeviceGlyph.App -> Lucide.MonitorSmartphone
}

private fun tvPlatform(label: String) = DevicePlatform(label, DeviceGlyph.Tv, "$label TV")

internal fun AccountDevice.platform(): DevicePlatform = when (client?.substringBefore('/')) {
    "web" -> DevicePlatform("Web", DeviceGlyph.Web, "Web browser")
    "android-phone" -> DevicePlatform("Android", DeviceGlyph.Phone, "Android phone")
    "android-tv" -> DevicePlatform("Android TV", DeviceGlyph.Tv, "Android TV")
    "ios" -> DevicePlatform("iOS", DeviceGlyph.Phone, "iPhone")
    "desktop-windows" -> DevicePlatform("Windows", DeviceGlyph.Computer, "Windows computer")
    "desktop-macos" -> DevicePlatform("macOS", DeviceGlyph.Computer, "Mac")
    "desktop-linux" -> DevicePlatform("Linux", DeviceGlyph.Computer, "Linux computer")
    "tv-web" -> tvPlatform("TV browser")
    "webos" -> tvPlatform("webOS")
    "tizen" -> tvPlatform("Tizen")
    "roku" -> tvPlatform("Roku")
    else -> if (kind == "browser") DevicePlatform("Web", DeviceGlyph.Web, "Web browser")
        else DevicePlatform("VIPTV app", DeviceGlyph.App, "VIPTV app")
}

internal fun AccountDevice.displayName(): String = name.trim().ifEmpty { platform().defaultName }

private fun AccountDevice.clientVersion(): String? = client?.substringAfter('/', "")
    ?.takeIf { it.isNotBlank() && it != "unknown" }

internal fun AccountDevice.platformLine(): String = listOfNotNull(platform().label, clientVersion()?.let { "VIPTV $it" },
    profile_name?.trim()?.takeIf { it.isNotEmpty() }).joinToString(" · ")

internal fun AccountDevice.activityLabel(nowMillis: Long, stamp: (Long) -> LocalStamp = ::localStamp): String? {
    if (current) return "Active now"
    val active = last_active_at?.takeIf { it > 0 } ?: return null
    val ageSeconds = (nowMillis / 1000 - active).coerceAtLeast(0)
    return when {
        ageSeconds < 5 * 60 -> "Active now"
        ageSeconds < 60 * 60 -> "Active ${ageSeconds / 60} min ago"
        ageSeconds < 24 * 60 * 60 -> "Active ${ageSeconds / 3600}h ago"
        else -> {
            val today = stamp(nowMillis)
            val then = stamp(active * 1000)
            if (today.epochDay - then.epochDay == 1L) "Active yesterday" else "Active ${then.monthDay(today.year)}"
        }
    }
}

internal fun AccountDevice.signedInLabel(nowMillis: Long, is24Hour: Boolean, stamp: (Long) -> LocalStamp = ::localStamp): String {
    val then = stamp(created_at * 1000)
    return "Signed in ${then.monthDay(stamp(nowMillis).year)}, ${formatTimeOfDay(then.hour, then.minute, is24Hour)}"
}

internal fun AccountDevice.activityLine(nowMillis: Long, is24Hour: Boolean, stamp: (Long) -> LocalStamp = ::localStamp): List<String> =
    listOfNotNull(activityLabel(nowMillis, stamp), signedInLabel(nowMillis, is24Hour, stamp))

internal data class DeviceGroups(val current: AccountDevice?, val others: List<AccountDevice>)

internal fun AccountDevices.groups(): DeviceGroups = DeviceGroups(devices.firstOrNull { it.current },
    devices.filterNot { it.current }.sortedByDescending { it.last_active_at?.takeIf { at -> at > 0 } ?: it.created_at })

internal data class DevicePermissions(val rename: (AccountDevice) -> Boolean, val signOut: (AccountDevice) -> Boolean,
    val signOutOthers: Boolean, val signOutAll: Boolean, val restricted: Boolean)

internal fun AccountDevices.permissions(legacyManage: Boolean): DevicePermissions {
    val manage = can_sign_out_others ?: legacyManage
    return DevicePermissions(
        rename = { it.can_rename == true },
        signOut = { manage && !it.current && it.can_sign_out },
        signOutOthers = can_sign_out_others == true && devices.any { !it.current },
        signOutAll = manage && can_sign_out_all,
        restricted = can_sign_out_others == false,
    )
}

internal const val DEVICES_RESTRICTED_NOTE = "Unlock parental controls or switch to an adult profile to change this."
internal const val DEVICES_LEAD_SUFFIX = "is signed in. Signing a device out doesn’t delete anything from the account."

internal fun devicesLead(snapshot: AccountDevices?): String =
    "Everywhere ${snapshot?.account?.name?.let { "${it}’s account" } ?: "your account"} $DEVICES_LEAD_SUFFIX"
