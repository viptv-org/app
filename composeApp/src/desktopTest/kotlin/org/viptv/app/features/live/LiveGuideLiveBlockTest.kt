package org.viptv.app.features.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.UiThreadRule
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class LiveGuideLiveBlockTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val channel = LiveChannel(
        Card(MediaIdentity("bbc", "live", emptyList()), provider_id = "xtream:1", title = "BBC World News", badges = emptyList()),
        number = "3765", id = "bbc", category = "International News")

    private fun texts(width: Int): List<String> {
        val scene = ImageComposeScene(400, 100, Density(1f)) {
            ViptvTheme(false) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    Box { LiveGuideLiveBlock(channel, LiveGuideMark.None, Modifier.width(width.dp).height(60.dp), onClick = {}) }
                }
            }
        }
        return try {
            repeat(3) { scene.render(it * 16_666_667L).close() }
            scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        } finally { scene.close() }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    @Test fun aNarrowBlockReadsLiveAloneWithoutADanglingSeparator() {
        assertEquals(listOf("Live"), texts(90))
    }

    @Test fun aWideBlockAddsTheDetail() {
        assertEquals(listOf("Live", "·", "International News"), texts(320))
    }
}
