@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.OfflineBanner
import org.viptv.app.components.OfflineStatus
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.components.TvBannerFocus
import org.viptv.app.components.TvOfflineBanner
import org.viptv.app.components.docks
import org.viptv.app.components.DockEdge
import org.viptv.app.components.rememberNoticeSpace
import org.viptv.app.features.home.HomeScreen
import org.viptv.app.features.home.TvHomeScreen
import org.viptv.app.preview.PreviewData
import org.viptv.app.preview.PreviewTvHome
import org.viptv.app.state.FailureKind
import org.viptv.app.state.MutationPhase
import org.viptv.app.state.OfflineCause
import org.viptv.app.state.PendingMutation
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.WriteFailure
import org.viptv.app.state.saveTarget
import org.viptv.app.theme.LocalTvTextScale
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card

internal class HomeTextSize2UiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Layout(val name: String, val w: Int, val h: Int, val density: Float, val tv: Boolean, val fontScale: Float = 1f, val tvScale: Float = 1f)
    private val layouts = listOf(
        Layout("phone-1.0", 390, 844, 3f, false, 1f),
        Layout("phone-1.3", 390, 844, 3f, false, 1.3f),
        Layout("phone-2.0", 390, 844, 3f, false, 2f),
        Layout("tv-1.0", 960, 540, 2f, true),
        Layout("tv-1.3", 960, 540, 2f, true, tvScale = 1.3f),
        Layout("tv-2.0", 960, 540, 2f, true, tvScale = 2f),
    )

    private val failure = WriteFailure("Could not reach your server. Check the connection and try again.", FailureKind.NoAnswer)
    private val offlineStatus = OfflineStatus(OfflineCause.ServerUnreachable, retry = {}, downloads = true)

    private fun Scene(
        layout: Layout,
        failure: Boolean = false,
        offline: Boolean = false,
    ): ImageComposeScene {
        val mutations = if (failure) PendingMutations(mapOf(
            saveTarget(PreviewData.hero) to PendingMutation(MutationPhase.Failed, this.failure))) else PendingMutations()
        return ImageComposeScene(layout.w * layout.density.toInt(), layout.h * layout.density.toInt(),
            Density(layout.density, layout.fontScale)) {
            CompositionLocalProvider(LocalTvTextScale provides layout.tvScale) {
                ViptvTheme(layout.tv) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) {
                        if (layout.tv) {
                            Column(Modifier.fillMaxSize()) {
                                if (offline) TvOfflineBanner(offlineStatus, null)
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                                        TvHomeScreen(PreviewTvHome.home, {}, {}, {}, {}, PreviewData.profile,
                                            summaryCards = PreviewTvHome.summaries, slides = listOf(PreviewData.hero) + PreviewData.posters.take(4))
                                    }
                                }
                            }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                if (offline) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.TopCenter) {
                                    OfflineBanner(offlineStatus, null)
                                }
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(mutations)) {
                                        HomeScreen(PreviewData.home, false, {}, {})
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private var frame = 0L
    private fun settle(scene: ImageComposeScene, frames: Int = 60) = repeat(frames) { scene.render(frame++ * 16_666_667L).close() }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
    private fun text(nodes: List<SemanticsNode>, value: String) = nodes.firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true
    }
    private fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single()
    }
    private fun captureScene(scene: ImageComposeScene, surface: String, name: String) {
        val dir = System.getenv("VIPTV_HOME_TEXT2_RENDER_DIR")?.let(::File)?.also { it.mkdirs() } ?: return
        scene.render(1_000_000_000L).use { image ->
            val target = File(dir, surface).also { it.mkdirs() }
            File(target, "$name.png").writeBytes(image.encodeToData()!!.bytes)
        }
    }

    @Test fun tvHeroKeepsItsTitleAndReasonClearOfTheNavigationAndTheFirstShelfHeadingOnScreen() {
        val failures = mutableListOf<String>()
        for (scale in listOf(1f, 1.3f, 2f)) for (offline in listOf(false, true)) for (failed in listOf(false, true)) {
            val layout = layouts.first { it.tv && it.tvScale == scale }
            val scene = Scene(layout, failure = failed, offline = offline)
            try {
                settle(scene, 90)
                captureScene(scene, layout.name, "tv-${if (failed) "failure" else "ok"}-${if (offline) "offline" else "online"}-$scale")
                val ns = nodes(scene)
                val at = "${layout.name} failure=$failed offline=$offline"
                val screenW = layout.w * layout.density; val screenH = layout.h * layout.density
                fun check(ok: Boolean, message: String) { if (!ok) failures += message }
                if (failed) {
                    val reason = text(ns, failure.reason)
                    if (reason == null) failures += "$at: the reason is drawn"
                    else {
                        val l = layout(reason)
                        val r = reason.boundsInRoot
                        check(!l.hasVisualOverflow && l.multiParagraph.height <= l.size.height + 1f, "$at: the reason is cut: $l")
                        check(r.right <= screenW + .5f && r.bottom <= screenH + .5f && r.left >= 0f && r.top >= 0f, "$at: the reason is on screen: $r")
                        check(r.top >= 132f * layout.density * 960 / 1920 - 1f, "$at: the reason is under the top navigation: $r")
                    }
                }
                val hero = text(ns, PreviewData.hero.title)
                if (hero == null) failures += "$at: the hero title is drawn"
                else {
                    val hr = hero.boundsInRoot
                    val hl = layout(hero)
                    check(!hl.hasVisualOverflow && hl.multiParagraph.height <= hl.size.height + 1f, "$at: the hero title is cut: $hl")
                    check(hr.top >= 132f * layout.density * 960 / 1920 - 1f, "$at: the hero title is under the top navigation: $hr")
                }
                val heading = text(ns, PreviewTvHome.home.rows.first().title)
                if (heading == null) failures += "$at: the first shelf heading is drawn"
                else {
                    val hb = heading.boundsInRoot
                    check(hb.top >= 0f && hb.bottom <= screenH + .5f, "$at: the first shelf heading is on screen: $hb of $screenH")
                }
            } finally { scene.close() }
        }
        assertEquals(emptyList(), failures, "TV Home at text 1.0/1.3/2.0")
    }

    @Test fun phoneHeroGrowsForTheFailureLineInsteadOfCuttingIt() {
        val failures = mutableListOf<String>()
        for (layout in layouts.filter { !it.tv }) {
            val scene = Scene(layout, failure = true, offline = false)
            try {
                settle(scene, 90)
                captureScene(scene, layout.name, "phone-failure")
                val ns = nodes(scene)
                val at = layout.name
                fun check(ok: Boolean, message: String) { if (!ok) failures += message }
                val reason = text(ns, failure.reason)
                if (reason == null) failures += "$at: the reason is drawn"
                else {
                    val l = layout(reason)
                    check(!l.hasVisualOverflow && l.multiParagraph.height <= l.size.height + 1f, "$at: the reason is cut: $l")
                    val r = reason.boundsInRoot
                    val screenH = layout.h * layout.density
                    check(r.bottom <= screenH + .5f && r.top >= 0f, "$at: the reason is on screen: $r")
                }
                val heading = text(ns, PreviewData.home.rows.first().title)
                if (heading == null) failures += "$at: the first shelf heading is drawn"
                else {
                    val hb = heading.boundsInRoot
                    check(hb.bottom <= layout.h * layout.density + .5f, "$at: the first shelf heading is on screen: $hb of ${layout.h * layout.density}")
                }
            } finally { scene.close() }
        }
        assertEquals(emptyList(), failures, "Phone Home at text 1.0/1.3/2.0")
    }
}
