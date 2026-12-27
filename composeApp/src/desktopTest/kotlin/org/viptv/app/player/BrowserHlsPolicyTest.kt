package org.viptv.app.player

import kotlin.test.*

class BrowserHlsPolicyTest {
    @Test fun safariUsesNativeHlsEvenWhenMseIsAvailable() {
        assertEquals(BrowserHlsEngine.Native, browserHlsEngine(mseSupported = true, nativeHlsSupported = true, chromium = false))
        assertEquals(BrowserHlsEngine.Native, browserHlsEngine(mseSupported = false, nativeHlsSupported = true, chromium = false))
    }

    @Test fun chromeAndAndroidChromeKeepMseEvenWhenNativeHlsIsAdvertised() {
        for (ua in listOf(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36",
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/140.0.0.0 Mobile/15E148 Safari/604.1",
        )) {
            assertTrue(isChromiumBrowser(ua), ua)
            assertEquals(BrowserHlsEngine.Mse, browserHlsEngine(mseSupported = true, nativeHlsSupported = true, chromium = true), ua)
        }
    }

    @Test fun firefoxAndBrowsersWithoutNativeHlsUseMseWhenAvailable() {
        val firefox = "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"
        assertFalse(isChromiumBrowser(firefox))
        assertEquals(BrowserHlsEngine.Mse, browserHlsEngine(mseSupported = true, nativeHlsSupported = false, chromium = false))
    }

    @Test fun aBrowserWithoutMseFallsBackToTheNativeVideoSource() {
        assertEquals(BrowserHlsEngine.Native, browserHlsEngine(mseSupported = false, nativeHlsSupported = true, chromium = true))
        assertEquals(BrowserHlsEngine.Native, browserHlsEngine(mseSupported = false, nativeHlsSupported = false, chromium = false))
    }

    @Test fun chromiumDetectionLeavesSafariAndFirefoxAlone() {
        for (ua in listOf(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1",
            "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0",
        )) {
            assertFalse(isChromiumBrowser(ua), ua)
        }
        assertTrue(isChromiumBrowser("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36 Edg/140.0.0.0"))
        assertTrue(isChromiumBrowser("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chromium/140.0.0.0 Safari/537.36"))
    }
}
