package org.viptv.app

import org.viptv.app.connection.XtreamAccountInfo
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamRefreshCounts
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.formatCount
import org.viptv.app.features.settings.xtreamCountsLabel
import org.viptv.app.features.settings.xtreamDateLabel
import org.viptv.app.features.settings.xtreamServerLabel
import org.viptv.app.features.settings.xtreamStatusLabel
import org.viptv.app.features.settings.xtreamStreamsLabel
import kotlin.test.*

class XtreamInfoFormatTest {
    private fun connection(scopes: XtreamScopes = XtreamScopes(), info: XtreamAccountInfo? = null,
        max: Int? = null, filterAdult: Boolean = scopes.filterAdult) = XtreamConnection(1, "Living room", scopes,
        true, XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(7300, 12416, 1527)), filterAdult, max, info)

    private val active = XtreamAccountInfo(status = "Active", expDate = "1767225600", activeCons = 1, maxConnections = 3,
        allowedOutputFormats = listOf("ts", "m3u8"), serverHost = "provider.example")

    @Test fun catalogCountsUseGroupedDigitsAndNames() {
        assertEquals("7,300", formatCount(7300))
        assertEquals("12,416", formatCount(12416))
        assertEquals("0", formatCount(0))
        assertEquals("7,300 live · 12,416 movies · 1,527 series",
            xtreamCountsLabel(XtreamRefreshCounts(7300, 12416, 1527)))
    }

    @Test fun statusPillCoversActiveTrialExpiredAndDisabled() {
        val now = 1_700_000_000_000L
        assertEquals("Active", xtreamStatusLabel(connection(info = active), now))
        assertEquals("Trial", xtreamStatusLabel(connection(info = active.copy(isTrial = true)), now))
        assertEquals("Expired", xtreamStatusLabel(connection(info = active.copy(expDate = "1000000000")), now))
        assertEquals("Disabled", xtreamStatusLabel(connection(scopes = XtreamScopes(enabled = false), info = active), now))
    }

    @Test fun connectionInfoLinesNameStreamsServerAndExpiry() {
        val c = connection(info = active)
        assertEquals("1 / 3 streams", xtreamStreamsLabel(c))
        assertEquals("provider.example · ts, m3u8", xtreamServerLabel(c))
        assertEquals("Jan 1, 2026", xtreamDateLabel("1767225600"))
    }

    @Test fun adultFilterDefaultsOnAndIsCarriedByScopes() {
        assertTrue(XtreamScopes().filterAdult, "the toggle defaults to hiding adult content")
        assertTrue(connection().filterAdult)
        assertFalse(connection(filterAdult = false).filterAdult)
    }
}
