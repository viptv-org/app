package org.viptv.app

import org.viptv.app.connection.platformPasskeyAuthenticator
import org.viptv.app.downloads.platformDownloads
import org.viptv.app.updates.reloadAppAction
import kotlin.test.*

class IosTouchCapabilitiesTest {
    @Test fun downloadsPasskeysAndAppReloadStayOffOnIos() {
        assertNull(platformDownloads(), "downloads have no iOS engine yet")
        assertFalse(platformPasskeyAuthenticator().available, "passkeys are not implemented on iOS yet")
        assertNull(reloadAppAction(), "iOS has no in-app update reload")
    }
}
