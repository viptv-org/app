package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.NativeTorrentApp.Companion.FAILURE
import org.viptv.app.NativeTorrentApp.Companion.torrent
import org.viptv.app.NativeTorrentApp.Open
import org.viptv.app.NativeTorrentApp.Runtime
import org.viptv.app.connection.ClientPlatform
import org.viptv.app.features.player.PlayerRoute
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
@RunWith(CaseRunner::class)
class NativeTorrentFailurePageUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    enum class Layout(val width: Int, val height: Int, val platform: ClientPlatform, val phone: Boolean, val television: Boolean, val actions: List<String>) {
        Phone(844, 390, ClientPlatform.AndroidPhone, phone = true, television = false, listOf("Retry", "Choose another source")),
        Television(1920, 1080, ClientPlatform.AndroidTv, phone = false, television = true, listOf("Retry", "Choose another source", "Back")),
    }
    private val layouts = Layout.entries

    @Test @Each("layouts") fun theFailurePageOffersTheSameTorrentAnotherSourceAndBack(layout: Layout) = NativeTorrentApp(layout.platform).use { device ->
        device.runtime = Runtime.Fails
        device.open()
        val scene = uiScene(layout.width, layout.height) { ViptvTheme(television = layout.television) {
            val state by device.app.state.collectAsState()
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                PlayerRoute(state, device.app, layout.television, layout.phone, browser = false, backChanged = {})
            }
        } }
        try {
            var frame = scene.renderUntil(device.clock, what = { "the focused Retry, saw ${labels(scene)}" }) { focused(scene) == listOf("Retry") }
            assertEquals(layout.actions, labels(scene).filter { it in layout.actions || it.startsWith("Try ") })
            assertTrue(scene.nodes().any { FAILURE in it.label() }, "${scene.nodes().map { it.label() }}")
            device.clock.act { button(scene, "Retry").config[SemanticsActions.OnClick].action!!.invoke() }
            frame = scene.renderUntil(device.clock, from = frame, what = { "the page after a failed Retry" }) { device.opens.size == 2 && "Retry" in labels(scene) }
            assertEquals(List(2) { Open(torrent.id, "native_torrent", null) }, device.opens.snapshot())
            device.clock.act { button(scene, "Choose another source").config[SemanticsActions.OnClick].action!!.invoke() }
            scene.renderUntil(device.clock, from = frame, what = { "the source picker" }) { device.state.playerSources }
            assertEquals(torrent.id, device.state.playingSource?.id)
        } finally { scene.close() }
    }

    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun buttons(scene: ImageComposeScene) = scene.nodes().filter { it.config.contains(SemanticsActions.OnClick) }
    private fun labels(scene: ImageComposeScene) = buttons(scene).map { it.label() }
    private fun button(scene: ImageComposeScene, label: String) = buttons(scene).first { it.label() == label }
    private fun focused(scene: ImageComposeScene) = buttons(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.map { it.label() }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun SemanticsNode.label(): String = flatten(this).firstNotNullOfOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } }.orEmpty()
}
