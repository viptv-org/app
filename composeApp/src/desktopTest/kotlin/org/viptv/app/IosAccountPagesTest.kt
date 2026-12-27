@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.entry.MobilePasswordPanel
import org.viptv.app.features.entry.MobileSignIn
import org.viptv.app.state.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

class IosAccountPagesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private var frame = 0L

    private fun scene(width: Int, content: @Composable () -> Unit): ImageComposeScene {
        frame = 0L
        return uiScene(width, 844, Density(1f)) {
            ViptvTheme(pointer = false) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }
    }

    private fun frames(scene: ImageComposeScene, count: Int = 12) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun hasText(node: SemanticsNode, value: String) =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == value }
    private fun fields(scene: ImageComposeScene) = nodes(scene).filter { it.config.contains(SemanticsActions.SetText) }

    private fun type(scene: ImageComposeScene, node: SemanticsNode, value: String) {
        assertTrue(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)), "cannot type into field")
        frames(scene, 20)
    }

    private fun click(scene: ImageComposeScene, label: String) {
        val used = scene.clickWhenReady("a clickable '$label'", from = frame) {
            nodes(scene).firstOrNull {
                it.config.contains(SemanticsActions.OnClick) && hasText(it, label)
            }
        }
        frame = used
        frames(scene)
    }

    @Test fun forgotPasswordUsesTheEnteredServerOriginInNativeSignIn() {
        val opened = EngineRequests<String>()
        val scene = scene(390) {
            MobilePasswordPanel("", false, null, { _, _, _ -> }, forgot = { opened += it })
        }
        try {
            frames(scene)
            type(scene, fields(scene).last(), "https://watch.example/")
            click(scene, "Forgot password?")
            assertEquals(listOf("https://watch.example"), opened.toList())
        } finally { scene.close() }
    }

    @Test fun createAccountFallbackUsesTheEnteredServerOriginInNativeSignIn() {
        val opened = EngineRequests<String>()
        val scene = scene(834) {
            MobileSignIn("", false, null, null, { _, _, _ -> }, registerNative = null, openRegister = { opened += it })
        }
        try {
            frames(scene)
            click(scene, "Create account")
            type(scene, fields(scene).single(), "https://watch.example/")
            click(scene, "Continue")
            assertEquals(listOf("https://watch.example"), opened.toList())
        } finally { scene.close() }
    }

    @Test fun nativeRegister404CallsBrowserOpenWithTheEnteredOrigin() = runBlocking {
        val opened = EngineRequests<String>()
        val store = object : RemoteSessionStore {
            override suspend fun read(): SavedRemoteSession? = null
            override suspend fun save(session: SavedRemoteSession) = error("no device session is stored on a 404")
            override suspend fun clear() = Unit
        }
        val remote = RemoteConnection("https://watch.example", store, HttpClient(MockEngine { request ->
            assertEquals("/api/auth/device/register", request.url.encodedPath)
            respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
        }) { configureTransport() }, browserMode = false)
        val controller = ApplicationController(this, store)
        controller.connection = remote
        try {
            controller.browserOpen = { opened += it }
            controller.registerAccount("https://watch.example", "viewer", "Viewer", "a long test password")
            controller.job!!.join()
            assertEquals(listOf("https://watch.example"), opened.toList())
            assertEquals("Create accounts through your server’s web sign-in page.", controller.state.value.error)
        } finally { remote.close() }
    }
}
