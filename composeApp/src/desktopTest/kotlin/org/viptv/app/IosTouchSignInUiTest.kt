@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import org.junit.Rule
import org.viptv.app.components.LocalKeyboardInsets
import org.viptv.app.components.LocalSystemBarInsets
import org.viptv.app.connection.LocalPasskeyAuthenticator
import org.viptv.app.connection.NoPasskeyAuthenticator
import org.viptv.app.connection.SERVER_ADDRESS_ERROR
import org.viptv.app.features.entry.LocalSignInKeyboardFocus
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import java.io.IOException
import kotlin.test.*

@TestTimeout(300)
class IosTouchSignInUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun answers(calls: EngineRequests<String>): suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { request ->
        calls += "${request.method.value} ${request.url.encodedPath}"
        when (request.url.encodedPath) {
            "/api/auth/device/login" -> respond(
                """{"access_token":"access-1","refresh_token":"refresh-1","session_id":"session-1"}""",
                HttpStatusCode.OK, json)
            "/api/auth/device/register" -> respond(
                """{"access_token":"access-1","refresh_token":"refresh-1","session_id":"session-1","csrf_token":"csrf","recovery_codes":["fixture"]}""",
                HttpStatusCode.OK, json)
            "/api/bootstrap" -> respond("""{"identity":{"profiles":[],"profile_id":null},"home":null}""", HttpStatusCode.OK, json)
            "/api/auth/logout" -> respond("{}", HttpStatusCode.OK, json)
            else -> respond("{}", HttpStatusCode.OK, json)
        }
    }

    private inner class Harness(
        val app: EntryApp,
        width: Int,
        height: Int,
        keyboard: Int = 0,
        topInset: Int = 0,
        bottomInset: Int = 0,
        keyboardFocus: Boolean = false,
    ) : AutoCloseable {
        val scene = uiScene(width, height, Density(1f)) {
            CompositionLocalProvider(
                LocalPasskeyAuthenticator provides NoPasskeyAuthenticator,
                LocalSignInKeyboardFocus provides keyboardFocus,
                LocalKeyboardInsets provides WindowInsets(bottom = keyboard),
                LocalSystemBarInsets provides WindowInsets(top = topInset, bottom = bottomInset),
            ) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    App(browser = false, providedController = app.controller, manageControllerLifecycle = false, defaultServer = "")
                }
            }
        }
        private var frame = 0L
        init { frames() }

        fun frames(count: Int = 24) {
            repeat(count) {
                app.clock.settle()
                scene.renderFrame(frame++ * FRAME_NANOS)
            }
        }

        fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
        fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun label(node: SemanticsNode) = text(node) + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
        fun shows(fragment: String) = nodes().any { label(it).contains(fragment, ignoreCase = true) }

        fun click(label: String) {
            val node = nodes().firstOrNull {
                it.config.contains(SemanticsActions.OnClick) && it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
            } ?: fail("no clickable '$label' among ${nodes().map(::text).filter { it.isNotBlank() }.distinct()}")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
        }

        fun fields(): List<SemanticsNode> = nodes().filter { it.config.contains(SemanticsActions.SetText) }
        fun type(node: SemanticsNode, value: String) {
            assertTrue(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)), "cannot type into field")
            frames(8)
        }

        fun scrollBy(delta: Float) {
            val scroller = nodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { range -> range.maxValue() > 0f } == true
            } ?: fail("no vertical scroller among ${nodes().map(::text).filter { it.isNotBlank() }.distinct()}")
            scroller.config[SemanticsActions.ScrollBy].action!!.invoke(0f, delta)
            frames(6)
        }

        override fun close() {
            scene.close()
            app.close()
        }
    }

    private fun openPassword(app: EntryApp, width: Int, height: Int, keyboard: Int = 0, top: Int = 0, bottom: Int = 0): Harness =
        Harness(app, width, height, keyboard, top, bottom).also { it.click("Use a password") }

    @Test fun freshInstallEntersTheServerAndSignsInOnPhoneAndTablet() {
        for ((width, height) in listOf(390 to 844, 834 to 1112)) {
            val calls = EngineRequests<String>()
            val app = EntryApp()
            app.answer = answers(calls)
            app.launch()
            openPassword(app, width, height).use { scene ->
                assertFalse(scene.shows("Welcome back"), "the web sign-in form must not be shown at ${width}x$height")
                assertFalse(scene.shows("passkey"), "the passkey button must not show on iOS")
                assertEquals(3, scene.fields().size, "username, password and the server address at ${width}x$height")
                scene.type(scene.fields()[0], "viewer")
                scene.type(scene.fields()[1], "secret")
                scene.type(scene.fields()[2], "http://watch.example")
                scene.click("Sign in")
                assertTrue(scene.shows(SERVER_ADDRESS_ERROR), "an HTTP address reports the shared error at ${width}x$height")
                assertFalse(calls.any { it.endsWith("/api/auth/device/login") }, "an invalid address never reaches the server")

                scene.type(scene.fields().last(), "https://watch.example/")
                scene.click("Sign in")
                scene.frames(40)
                assertTrue(calls.any { it.endsWith("/api/auth/device/login") }, "the password sign-in reaches device login")
                assertFalse(calls.any { it.endsWith("/api/auth/login") }, "iOS must not use the browser login route")
                assertEquals("https://watch.example", app.controller.connection?.origin, "the trailing slash is removed at ${width}x$height")
                assertNotEquals(Screen.Connect, app.controller.state.value.screen, "a successful sign-in leaves Connect at ${width}x$height")
            }
        }
    }

    @Test fun freshInstallCanCreateAnAccountNativelyFromTheTouchShell() {
        val calls = EngineRequests<String>()
        val app = EntryApp()
        app.answer = answers(calls)
        app.launch()
        Harness(app, 390, 844).use { scene ->
            scene.click("Create account")
            val address = scene.fields().single()
            scene.type(address, "https://watch.example")
            scene.click("Continue")
            assertEquals(4, scene.fields().size, "username, display name, password and confirmation")
            for ((index, value) in listOf("viewer", "Viewer", "a long test password", "a long test password").withIndex()) {
                scene.type(scene.fields()[index], value)
            }
            scene.click("Create account")
            scene.frames(40)
            assertTrue(calls.any { it.endsWith("/api/auth/device/register") }, "create account uses the native device route: $calls")
            assertFalse(calls.any { it.endsWith("/api/auth/register") }, "iOS must not use the browser register route")
            assertNotEquals(Screen.Connect, app.controller.state.value.screen)
        }
    }

    @Test fun aServerThatDoesNotAnswerShowsTheExistingMessage() {
        val app = EntryApp()
        app.answer = { throw IOException("no route to host") }
        app.launch()
        openPassword(app, 390, 844).use { scene ->
            scene.type(scene.fields()[0], "viewer")
            scene.type(scene.fields()[1], "secret")
            scene.type(scene.fields()[2], "https://watch.example")
            scene.click("Sign in")
            scene.frames(40)
            assertEquals("Could not reach your server. Check the connection and try again.", app.controller.state.value.error)
            assertTrue(scene.shows("Could not reach your server"), "the reachability error is shown")
            assertEquals(Screen.Connect, app.controller.state.value.screen)
        }
    }

    @Test fun signInFieldsAndButtonStayReachableAboveTheKeyboardAt390x844() {
        val app = EntryApp()
        app.launch()
        openPassword(app, 390, 844, keyboard = 336, top = 47, bottom = 34).use { scene ->
            assertFalse(scene.shows("Passkey"), "passkeys stay off while the keyboard is open")
            val visibleTop = 47f
            val visibleBottom = 844f - 336f
            fun reachable(node: SemanticsNode) = node.boundsInRoot.top >= visibleTop - .5f && node.boundsInRoot.bottom <= visibleBottom + .5f
            fun signInNode() = scene.nodes().first { node ->
                node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Sign in" }
            }
            scene.scrollBy(-4000f)
            assertTrue(reachable(scene.fields().first()), "the username field is not reachable above the keyboard: ${scene.fields().first().boundsInRoot}")
            var passwordReached = reachable(scene.fields()[1])
            var serverReached = reachable(scene.fields()[2])
            var buttonReached = reachable(signInNode())
            repeat(30) {
                scene.scrollBy(80f)
                val fields = scene.fields()
                passwordReached = passwordReached || reachable(fields[1])
                serverReached = serverReached || reachable(fields[2])
                buttonReached = buttonReached || reachable(signInNode())
            }
            assertTrue(passwordReached, "the password field never scrolls above the keyboard")
            assertTrue(serverReached, "the server field never scrolls above the keyboard")
            assertTrue(buttonReached, "the Sign in button never scrolls above the keyboard")
        }
    }

    @Test fun theScreenshotLaunchOpensThePasswordPanelWithFocus() {
        val app = EntryApp()
        app.launch()
        Harness(app, 390, 844, keyboardFocus = true).use { scene ->
            assertTrue(scene.shows("Sign in with a password"), "the screenshot launch lands on the password panel")
            assertEquals(3, scene.fields().size, "the password panel has username, password and server fields")
        }
    }

    @Test fun touchPlayerHasNoFullscreenControlOnIos() {
        val app = EntryApp()
        app.launch()
        app.controller.mutable.value = org.viptv.app.state.ApplicationState(
            screen = Screen.Player, selectedProfile = "1", profiles = listOf(org.viptv.app.connection.Profile("1", "Viewer", null)),
            localMode = true, home = org.viptv.app.preview.PreviewData.home,
            sourceTitle = org.viptv.app.preview.PreviewData.playerTitle, sources = org.viptv.app.preview.PreviewData.sources,
            playingSource = org.viptv.app.preview.PreviewData.sources.first(), playerReturn = Screen.Home,
        )
        Harness(app, 390, 844).use { scene ->
            scene.frames(40)
            assertFalse(scene.shows("fullscreen"), "the touch iOS player must not show a fullscreen control")
        }
    }
}
