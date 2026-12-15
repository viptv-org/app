@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.entry.*
import org.viptv.app.features.settings.*
import org.viptv.app.state.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class PasskeyFollowupsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val origin = "https://watch.example"
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private class FakeWebAuthn(override val available: Boolean = true, private val conditional: Boolean = true) : PasskeyAuthenticator {
        override suspend fun conditionalAvailable() = conditional
        override suspend fun create(publicKey: JsonObject) = buildJsonObject { put("id", "cred") }
        override suspend fun get(publicKey: JsonObject, conditional: Boolean) = buildJsonObject { put("id", "cred") }
        override fun suggestedName() = "Chrome on Linux"
    }

    @Test fun passkeyOnlyBlocksChangePasswordAndTurningPasswordBackOnRestoresIt() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val requests = EngineRequests<String>()
        var passwordLoginEnabled = false
        var steppedUp = false
        val remote = RemoteConnection(origin, store, HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            requests += "${request.method.value} $path"
            when (path) {
                "/api/auth/me" -> respond(
                    """{"account":{"id":"1","username":"viewer","name":"Viewer","role":"owner"},
                        "security":{"password_login":$passwordLoginEnabled,"totp_enabled":false,"passkeys":1,"recovery_code_set":true}}""",
                    HttpStatusCode.OK, json)
                "/api/auth/passkeys" -> respond(
                    """{"passkeys":[{"id":"k1","name":"Laptop","transports":[],"backed_up":true,"created_at":100,"last_used_at":null}],
                        "password_login":$passwordLoginEnabled,"max_passkeys":20}""",
                    HttpStatusCode.OK, json)
                "/api/auth/security" -> respond(
                    """{"password_login":$passwordLoginEnabled,"passkeys":1,"recovery_code_set":true}""",
                    HttpStatusCode.OK, json)
                "/api/auth/password-login" -> {
                    if (!steppedUp) {
                        respond("""{"error":"Confirm it's you.","error_code":"step_up_required"}""", HttpStatusCode.Forbidden, json)
                    } else {
                        passwordLoginEnabled = true
                        respond("""{"password_login":true,"password_login_disabled":false}""", HttpStatusCode.OK, json)
                    }
                }
                "/api/auth/passkeys/step-up/start" -> respond("""{"challenge_id":"c1","publicKey":{"challenge":"abc"}}""", HttpStatusCode.OK, json)
                "/api/auth/passkeys/step-up/finish" -> {
                    steppedUp = true
                    respond("""{"ok":true}""", HttpStatusCode.OK, json)
                }
                else -> respond("{}", HttpStatusCode.NotFound, json)
            }
        }) { configureTransport() }, browserMode = true)
        val controller = ApplicationController(scope, store)
        controller.connection = remote
        controller.mutable.value = ApplicationState(
            screen = Screen.Settings,
            selectedProfile = "1",
            profiles = listOf(Profile("1", "Viewer", null)),
            settingsPage = SettingsPage("Account"),
        )
        val scene = Surfaces.web.scene(deterministicImages, heightDp = 1200) {
            val state by controller.state.collectAsState()
            Surfaces.web.Themed {
                CompositionLocalProvider(LocalPasskeyAuthenticator provides FakeWebAuthn()) {
                    SettingsRoute(state, controller, browser = true, television = false, desktop = false)
                }
            }
        }
        val ui = Ui(scene)
        try {
            ui.await("Password Off row") { ui.has("Password Passkey-only sign-in is on. Off") }
            assertFalse(ui.clickable("Password"), "Password row must not be clickable while passkey-only is on")

            controller.showSettingsPage(SettingsPage("Password"))
            ui.frames()
            assertFalse(ui.has("Change password"), "Change password must never open while passkey-only is on")
            assertEquals("Account", controller.state.value.settingsPage?.section)

            ui.click("Passkey-only sign-in")
            ui.await("Turn password sign-in back on dialog") { ui.has("Turn password sign-in back on") }
            ui.type("New password", "fresh-strong-password-1")
            ui.type("Confirm new password", "fresh-strong-password-1")
            ui.click("Turn on password sign-in")
            ui.await("Passkey step-up dialog") { ui.has("Confirm it's you") }
            ui.click("Use a passkey")
            ui.await("Password On row") { ui.has("Password On") }
            assertTrue(ui.clickable("Password"), "Password row becomes clickable once password sign-in is back on")

            ui.click("Password")
            ui.await("Change password screen") { ui.has("Change password") }
            assertTrue("PUT /api/auth/password-login" in requests)
        } finally {
            scene.close()
            scope.cancel()
            remote.close()
        }
    }

    @Test fun phoneAndDesktopPasskeyOnlyRefusalButtonReturnsToAllSignInOptions() {
        for (surface in listOf(Surfaces.phone, Surfaces.desktop1280)) {
            val started = mutableListOf<String>()
            val scene = surface.scene(deterministicImages) {
                surface.Themed {
                    CompositionLocalProvider(
                        LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) {} },
                        LocalClipboardManager provides object : ClipboardManager {
                            override fun getText() = AnnotatedString("")
                            override fun setText(text: AnnotatedString) {}
                        },
                    ) {
                        ConnectScreen(
                            browser = false,
                            origin = origin,
                            busy = false,
                            error = passkeyOnlyMessage,
                            local = null,
                            connect = { _, _, _ -> },
                            desktop = surface.desktop,
                            phone = surface.compact,
                            television = false,
                            startPairing = { started += it },
                            errorCode = passkeyOnlyCode,
                        )
                    }
                }
            }
            val ui = Ui(scene)
            try {
                ui.frames()
                ui.click("Use a password")
                ui.await("passkey-only refusal copy") { ui.has(passkeyOnlyAppMessage) }
                assertTrue(ui.clickable(allSignInOptionsLabel), "${surface.name}: All sign-in options button must be clickable")
                ui.click(allSignInOptionsLabel)
                ui.await("sign-in options screen") { ui.has("Continue in browser") && ui.has("Use another device") }
                ui.click("Continue in browser")
                ui.await("browser pairing starts") { started.isNotEmpty() }
                assertEquals(listOf(origin), started)
                assertFalse(ui.has(passkeyOnlyAppMessage), "${surface.name}: pairing step must not carry the password refusal error")
            } finally {
                scene.close()
            }
        }
    }

    @Test fun unsupportedServer404RendersExactCopyAcrossPasskeysStepUpAndSignIn() = runBlocking {
        val unsupportedKeys = object : PasskeyAccount {
            override suspend fun security(): PasskeySecurity? = null
            override suspend fun stepUpWithPasskey(authenticator: PasskeyAuthenticator) = Unit
            override suspend fun register(authenticator: PasskeyAuthenticator, name: String) = error("unused")
            override suspend fun rename(id: String, name: String) = error("unused")
            override suspend fun remove(id: String) = Unit
            override suspend fun setPasswordLogin(enabled: Boolean, password: String?) = Unit
        }
        val modelScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val model = PasskeySettingsModel(unsupportedKeys, FakeWebAuthn(), modelScope, AccountConfirmations()).also { it.load() }
        val passkeysScene = Surfaces.desktop1280.scene(deterministicImages) {
            Surfaces.desktop1280.Themed { PasskeysContent(model, compact = false) }
        }
        try {
            val ui = Ui(passkeysScene)
            ui.frames()
            assertTrue(ui.has(passkeyUnsupportedMessage))
            assertFalse(ui.has("Retry"))
        } finally {
            passkeysScene.close()
            modelScope.cancel()
        }

        val stepUpScene = Surfaces.desktop1280.scene(deterministicImages) {
            Surfaces.desktop1280.Themed {
                StepUpDialog(
                    totpEnabled = false,
                    passkeyOnly = true,
                    passkey = { throw RemoteFailure(404, "API route not found") },
                    verify = { _, _ -> },
                    done = {},
                )
            }
        }
        try {
            val ui = Ui(stepUpScene)
            ui.frames()
            ui.click("Use a passkey")
            ui.await("step-up 404 unsupported message") { ui.has(passkeyUnsupportedMessage) }
        } finally {
            stepUpScene.close()
        }

        val approvalConnection = RemoteConnection(origin, store, HttpClient(MockEngine {
            respond("""{"error":"API route not found"}""", HttpStatusCode.NotFound, json)
        }) { configureTransport() }, browserMode = true)
        val approval = DeviceApprovalController(this) { approvalConnection }
        val approvalMessage = CompletableDeferred<String?>()
        approval.signInWithPasskey(FakeWebAuthn()) { signedIn, message ->
            assertFalse(signedIn)
            approvalMessage.complete(message)
        }
        assertEquals(passkeyUnsupportedMessage, approvalMessage.await())
        approval.reset()

        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = ApplicationController(controllerScope, store, remoteFactory = { target, saved ->
            RemoteConnection(target, saved, HttpClient(MockEngine {
                respond("""{"error":"API route not found"}""", HttpStatusCode.NotFound, json)
            }) { configureTransport() }, browserMode = true)
        })
        try {
            controller.offerPasskeyAutofill(origin, FakeWebAuthn())
            assertNull(controller.state.value.error, "background conditional autofill stays quiet on 404")

            controller.connectWithPasskey(origin, FakeWebAuthn())
            controller.job?.join()
            assertEquals(passkeyUnsupportedMessage, controller.state.value.error)
        } finally {
            controllerScope.cancel()
        }
    }

    private class Ui(val scene: ImageComposeScene) {
        private var frame = 0L
        fun frames(count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun texts() = nodes().map(::text).filter { it.isNotEmpty() }
        fun has(value: String) = nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == value } } ||
            value in texts()
        private fun labelled(node: SemanticsNode, value: String) =
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true
        fun clickable(value: String) = nodes().any { labelled(it, value) && it.config.contains(SemanticsActions.OnClick) }
        fun click(value: String) {
            val node = assertNotNull(nodes().lastOrNull { labelled(it, value) && it.config.contains(SemanticsActions.OnClick) },
                "No clickable \"$value\": ${texts()}")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
        }
        fun type(label: String, value: String) {
            val field = assertNotNull(nodes().lastOrNull { node ->
                node.config.contains(SemanticsActions.SetText) && text(node).startsWith(label)
            }, "No field \"$label\": ${texts()}")
            assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
            frames()
        }
        fun await(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(timeout = 10.seconds, from = frame, what = what, condition = condition)
            frames()
        }
    }
}
