package org.viptv.app

import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.features.settings.*
import org.viptv.app.format.LocalStamp
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.*

class AccountDevicePresentationTest {
    private val utc: (Long) -> LocalStamp = { millis ->
        Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).let { LocalStamp(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute) }
    }
    private val now = Instant.parse("2026-12-15T18:00:00Z").toEpochMilli()
    private fun at(iso: String) = Instant.parse(iso).epochSecond

    private fun device(client: String? = null, kind: String = "device", name: String = "", active: Long? = null,
        created: Long = at("2026-12-14T15:42:00Z"), current: Boolean = false, profile: String? = null) =
        AccountDevice("id", name, kind, created, current, !current, client = client, last_active_at = active, profile_name = profile)

    @Test fun platformsPickTheirIconLabelAndDefaultName() {
        val cases = listOf(
            device("web/1.42.0", "browser") to Triple("Web", DeviceGlyph.Web, "Web browser"),
            device("android-phone/1.42.0") to Triple("Android", DeviceGlyph.Phone, "Android phone"),
            device("android-tv/1.42.0") to Triple("Android TV", DeviceGlyph.Tv, "Android TV"),
            device("ios/1.0") to Triple("iOS", DeviceGlyph.Phone, "iPhone"),
            device("desktop-windows/1.0") to Triple("Windows", DeviceGlyph.Computer, "Windows computer"),
            device("desktop-macos/1.0") to Triple("macOS", DeviceGlyph.Computer, "Mac"),
            device("desktop-linux/1.0") to Triple("Linux", DeviceGlyph.Computer, "Linux computer"),
            device("webos/2.0") to Triple("webOS", DeviceGlyph.Tv, "webOS TV"),
            device("roku/2.0") to Triple("Roku", DeviceGlyph.Tv, "Roku TV"),
            device("tv-web/2.0") to Triple("TV browser", DeviceGlyph.Tv, "TV browser TV"),
            device(null, "browser") to Triple("Web", DeviceGlyph.Web, "Web browser"),
            device(null, "device") to Triple("VIPTV app", DeviceGlyph.App, "VIPTV app"),
        )
        cases.forEach { (device, expected) ->
            val platform = device.platform()
            assertEquals(expected, Triple(platform.label, platform.glyph, platform.defaultName), device.client)
            assertEquals(expected.third, device.displayName())
        }
        assertEquals("Den TV", device("android-tv/1.0", name = "  Den TV ").displayName())
    }

    @Test fun theFirstLineNamesPlatformVersionAndProfile() {
        assertEquals("Android TV · VIPTV 1.41.2 · Kids", device("android-tv/1.41.2", profile = "Kids").platformLine())
        assertEquals("Web", device("web/unknown", "browser").platformLine())
        assertEquals("VIPTV app", device().platformLine())
    }

    @Test fun activityReadsLikeTheSpec() {
        fun label(iso: String?, current: Boolean = false) = device(active = iso?.let(::at), current = current).activityLabel(now, utc)
        assertEquals("Active now", label(null, current = true))
        assertEquals("Active now", label("2026-12-15T17:56:00Z"))
        assertEquals("Active 42 min ago", label("2026-12-15T17:18:00Z"))
        assertEquals("Active 2h ago", label("2026-12-15T15:30:00Z"))
        assertEquals("Active 17h ago", label("2026-12-15T00:30:00Z"))
        assertEquals("Active yesterday", label("2026-12-14T09:00:00Z"))
        assertEquals("Active Dec 10", label("2026-12-10T09:00:00Z"))
        assertEquals("Active Dec 14, 2025", label("2025-12-14T09:00:00Z"))
        assertNull(label(null))
    }

    @Test fun signedInNamesTheExactMomentInEitherClock() {
        val sameYear = device(created = at("2026-12-14T15:42:00Z"))
        assertEquals("Signed in Dec 14, 3:42 PM", sameYear.signedInLabel(now, false, utc))
        assertEquals("Signed in Dec 14, 15:42", sameYear.signedInLabel(now, true, utc))
        assertEquals("Signed in Jan 2, 2025, 9:05 AM", device(created = at("2025-01-02T09:05:00Z")).signedInLabel(now, false, utc))
        assertEquals(listOf("Signed in Dec 14, 3:42 PM"), sameYear.activityLine(now, false, utc))
    }

    @Test fun otherDevicesSortByActivityThenSignInAndPermissionsFollowTheServer() {
        val list = AccountDevices(AccountIdentity("1", "u", "U", "member"), listOf(
            AccountDevice("me", "", "browser", 10, current = true, can_sign_out = false, can_rename = true),
            AccountDevice("old", "", "device", 50, current = false, can_sign_out = true, can_rename = true),
            AccountDevice("busy", "", "device", 20, current = false, can_sign_out = true, last_active_at = 900, can_rename = true),
            AccountDevice("fresh", "", "device", 100, current = false, can_sign_out = true, can_rename = true),
        ), can_sign_out_all = true, can_sign_out_others = true)
        val groups = list.groups()
        assertEquals("me", groups.current?.id)
        assertEquals(listOf("busy", "fresh", "old"), groups.others.map { it.id })
        val allowed = list.permissions(legacyManage = false)
        assertTrue(allowed.signOutOthers && allowed.signOutAll && !allowed.restricted)
        assertTrue(allowed.rename(groups.current!!))
        assertFalse(allowed.signOut(groups.current!!))
        assertTrue(allowed.signOut(groups.others.first()))
        val locked = list.copy(can_sign_out_all = false, can_sign_out_others = false,
            devices = list.devices.map { it.copy(can_rename = false, can_sign_out = false) })
        val kids = locked.permissions(legacyManage = true)
        assertTrue(kids.restricted)
        assertFalse(kids.signOutOthers || kids.signOutAll || kids.rename(locked.devices[1]) || kids.signOut(locked.devices[1]))
        val legacy = list.copy(can_sign_out_others = null, devices = list.devices.map { it.copy(can_rename = null) })
        assertFalse(legacy.permissions(legacyManage = false).signOut(list.devices[1]), "an old server keeps the owner-only gate")
        assertTrue(legacy.permissions(legacyManage = true).signOut(list.devices[1]))
        assertFalse(legacy.permissions(legacyManage = true).signOutOthers, "an old server has no sign-out-others route")
        assertFalse(legacy.permissions(legacyManage = true).rename(legacy.devices[1]), "an old server has no rename route")
    }
}
