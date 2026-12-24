@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.settings.AddonSettings
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.*
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection
import kotlin.test.*

@TestTimeout(300)
class AddonConfigureBrowserTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val link = "https://watch.example/api/addons/configure/ticket-1"
    private val noBrowser = "Open this address in a browser on your phone or computer."
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun configured(open: (String) -> Unit): AddonConfigureRequest? = ControllerClock().use { clock ->
        val remote = RemoteConnection("https://watch.example", store, clock.server {
            respond("""{"configure_url":"/api/addons/configure/ticket-1","expires_in":300}""", HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"))
        })
        try {
            val controller = ApplicationController(clock.scope, store).also {
                it.connection = remote
                it.browserOpen = open
                it.mutable.value = ApplicationState(screen = Screen.Settings, selectedProfile = "default")
            }
            clock.act { controller.configureAddon("addon:2") }
            assertEquals(Screen.Settings, controller.state.value.screen)
            assertNull(controller.state.value.error)
            controller.state.value.addonConfigure
        } finally { remote.close() }
    }

    @Test fun aDeviceWithoutABrowserShowsTheAddressToOpen() {
        assertEquals("$noBrowser\n$link", configured { throw LocalFailure(noBrowser) }?.failure)
    }

    @Test fun anOpenedBrowserLeavesNoFailure() {
        var opened: String? = null
        assertNull(configured { opened = it }?.failure)
        assertEquals(link, opened)
    }

    @Test fun theAddressIsReadableOnEveryLayoutThatOpensABrowser() {
        for (surface in Surfaces.all.filterNot { it.television }) {
            page(surface, null).let { scene -> try { scene.capture("VIPTV_RENDER_DIR", surface, "before", FRAMES) } finally { scene.close() } }
            val scene = page(surface, "$noBrowser\n$link")
            try {
                scene.capture("VIPTV_RENDER_DIR", surface, "after", FRAMES)
                val message = scene.nodeWith(link)
                val layout = mutableListOf<TextLayoutResult>().also { message.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
                assertFalse(layout.overflowsWidth() || layout.multiParagraph.didExceedMaxLines || layout.size.height < layout.multiParagraph.height - 1f,
                    "$surface shows the whole address")
                val retry = scene.nodeWith("Try again").boundsInRoot
                assertTrue(retry.width > 0 && retry.right <= surface.width && retry.bottom <= surface.height, "$surface keeps Try again on the screen: $retry")
                assertTrue(message.boundsInRoot.right <= retry.left, "$surface keeps the address clear of Try again")
            } finally { scene.close() }
        }
    }

    private fun page(surface: TestSurface, failure: String?): ImageComposeScene {
        val addons = (1..3).map { IntegrationConnection("addon:$it", "stremio", "1", null, "Fixture $it", true, 1, listOf(Capability.DISCOVERY)) }
        val scene = surface.scene(deterministicImages) {
            surface.Themed {
                AddonSettings(false, addons, addons.map { it.id }.toSet(), false, null, null, {}, { _, _ -> }, {},
                    managementAvailable = true, configurableAddons = setOf("addon:2"), configureFailure = failure?.let { "addon:2" to it })
            }
        }
        repeat(20) { scene.render(FRAMES * it / 20).close() }
        return scene
    }

    private fun ImageComposeScene.nodeWith(text: String): SemanticsNode {
        fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        return semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }.first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { text in it.text } == true
        }
    }

    private companion object { const val FRAMES = 400_000_000L }
}
