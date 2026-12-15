package org.viptv.app.connection

import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceNamesTest {
    @Test fun aBrowserNamesItselfByBrowserAndSystem() {
        val cases = mapOf(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" to "Chrome on Linux",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1" to "Safari on iPhone",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14.6; rv:133.0) Gecko/20100101 Firefox/133.0" to "Firefox on macOS",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0" to "Edge on Windows",
            "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/26.0 Chrome/122.0.0.0 Mobile Safari/537.36" to "Samsung Internet on Android",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 OPR/115.0.0.0" to "Opera on Windows",
            "Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" to "Chrome on ChromeOS",
            "Mozilla/5.0 (iPad; CPU OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0 Mobile/15E148 Safari/604.1" to "Chrome on iPad",
            "SomethingNew/1.0 (Windows NT 10.0)" to "Browser on Windows",
            "Mozilla/5.0 Firefox/133.0" to "Firefox",
            "" to "Web browser",
        )
        cases.forEach { (agent, name) -> assertEquals(name, browserDeviceName(agent), agent) }
    }

    @Test fun androidNamesTheHardwareWithFireTvCalledOut() {
        assertEquals("Fire TV", androidDeviceName(true, "Amazon", "AFTKA"))
        assertEquals("SHIELD Android TV", androidDeviceName(true, "NVIDIA", "SHIELD Android TV"))
        assertEquals("Android TV", androidDeviceName(true, "Generic", " "))
        assertEquals("Pixel 8", androidDeviceName(false, "Google", "Pixel 8"))
        assertEquals("Android phone", androidDeviceName(false, "Google", ""))
    }
}
