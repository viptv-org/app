package org.viptv.app.connection

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController
import platform.UIKit.*
import kotlin.test.*

class AccountAuthorizationIosTest {
    @Test fun activeWindowLookupIsNilSafeWithoutScenes() {
        assertNull(activeWindowRoot(emptyList<UIWindowScene>()))
    }

    @Test fun topmostControllerFollowsPresentedControllers() {
        val root = UIViewController()
        val modal = UIViewController()
        val sheet = UIViewController()
        assertEquals(sheet, topmostController(root) { current ->
            when (current) {
                root -> modal
                modal -> sheet
                else -> null
            }
        })
        assertNull(topmostController(null) { null })
    }

    @Test fun presenterPresentsSafariFromTheTopmostController() {
        val root = UIViewController()
        val modal = UIViewController()
        var from: UIViewController? = null
        var shown: UIViewController? = null
        val presented = presentAccountAuthorization(
            "https://example.test/account",
            root,
            presented = { if (it === root) modal else null },
            present = { host, controller -> from = host; shown = controller },
        )
        assertSame(modal, from)
        assertTrue(presented is SFSafariViewController)
        assertSame(presented, shown)
    }

    @Test fun presenterDoesNothingWithoutAHostOrAValidAddress() {
        var calls = 0
        val present: (UIViewController, UIViewController) -> Unit = { _, _ -> calls++ }
        assertNull(presentAccountAuthorization("https://example.test/account", null, present = present))
        assertNull(presentAccountAuthorization("://", UIViewController(), present = present))
        assertEquals(0, calls)
    }

    @Test fun httpAndHttpsInAnyCaseGoToSafari() {
        for (url in listOf("HTTPS://example.test/account", "http://example.test/account")) {
            var presented = 0
            var external = 0
            val controller = presentAccountAuthorization(
                url, UIViewController(),
                present = { _, _ -> presented++ },
                openExternal = { external++ },
            )
            assertNotNull(controller)
            assertEquals(1, presented)
            assertEquals(0, external)
        }
    }

    @Test fun otherSchemesOpenExternallyAndNeverSafari() {
        for (url in listOf("stremio://example.test/account", "mailto:viewer@example.test", "myapp://open")) {
            var presented = 0
            var external: NSURL? = null
            val controller = presentAccountAuthorization(
                url, UIViewController(),
                present = { _, _ -> presented++ },
                openExternal = { external = it },
            )
            assertNull(controller)
            assertEquals(0, presented)
            assertEquals(url, external?.absoluteString)
        }
    }

    @Test fun unusableAddressesDoNothing() {
        for (url in listOf("example.test/account", "HTTPS:///missing-host", "://")) {
            var presented = 0
            var external = 0
            val controller = presentAccountAuthorization(
                url, UIViewController(),
                present = { _, _ -> presented++ },
                openExternal = { external++ },
            )
            assertNull(controller)
            assertEquals(0, presented)
            assertEquals(0, external)
        }
    }
}
