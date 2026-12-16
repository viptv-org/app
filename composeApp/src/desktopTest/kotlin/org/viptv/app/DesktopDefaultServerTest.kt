package org.viptv.app

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopDefaultServerTest {
    @Test fun acceptsValidHttpsOriginsAndNormalizesTrailingSlashAndCase() {
        assertEquals("https://beta-viptv.syek.tech", desktopDefaultServer("https://beta-viptv.syek.tech"))
        assertEquals("https://beta-viptv.syek.tech", desktopDefaultServer("  HTTPS://Beta-VIPTV.Syek.Tech/  "))
        assertEquals("https://viptv.local.test:18445", desktopDefaultServer("https://viptv.local.test:18445/"))
    }

    @Test fun rejectsBlankHttpCredentialsPathsQueriesAndFragments() {
        assertEquals("", desktopDefaultServer(null))
        assertEquals("", desktopDefaultServer("   "))
        assertEquals("", desktopDefaultServer("http://beta-viptv.syek.tech"))
        assertEquals("", desktopDefaultServer("https://user:pass@beta-viptv.syek.tech"))
        assertEquals("", desktopDefaultServer("https://beta-viptv.syek.tech/api"))
        assertEquals("", desktopDefaultServer("https://beta-viptv.syek.tech?a=1"))
        assertEquals("", desktopDefaultServer("https://beta-viptv.syek.tech#frag"))
    }
}
