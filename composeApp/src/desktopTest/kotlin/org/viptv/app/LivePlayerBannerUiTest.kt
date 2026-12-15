@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.LiveSurfOverlay
import org.viptv.app.features.live.SurfSettleMillis
import org.viptv.app.features.live.surfChannel
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.LiveGuide
import org.viptv.engine.wire.LiveProgram
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LivePlayerBannerUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val cn = surfChannel(506, "Cartoon Network", group = "Kids")
    private val cnWest = surfChannel(508, "Cartoon Network (W)", group = "Kids")
    private val nowMillis = 1_700_000_600_000L
    private val guide = LiveGuide(
        channel_id = cn.id,
        programs = listOf(
            LiveProgram("p1", "Teen Titans Go!", start_millis = nowMillis - 4 * 60_000L, end_millis = nowMillis + 8 * 60_000L),
            LiveProgram("p2", "We Baby Bears", start_millis = nowMillis + 8 * 60_000L, end_millis = nowMillis + 23 * 60_000L),
        ),
        availability = Availability.AVAILABLE,
    )

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun texts(scene: ImageComposeScene) = nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
    private fun descriptions(scene: ImageComposeScene) = nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    @Test fun desktopLiveControlsShowChannelBannerProgrammeProgressAndLiveActionsWithoutVodClutter() {
        val scope = TestScope()
        val surf = LiveSurf(scope) { }.also { it.start(listOf(cn, cnWest), cn.id) }
        var choseSources = 0
        var visibleReported: Boolean? = null
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(television = false, pointer = true) {
                LiveSurfOverlay(surf, mapOf(cn.id to guide), {}, nowMillis = nowMillis, showBanner = !(visibleReported ?: false)) {
                    PlayerScreen(
                        input = null,
                        paused = true,
                        toggle = {},
                        observe = {},
                        close = {},
                        title = cn.channel.card,
                        tvExtras = TvPlaybackExtras(sourceLabel = "Provider A"),
                        chooseSources = { choseSources++ },
                        desktopShortcuts = true,
                        liveSurf = surf,
                        liveChannel = cn,
                        liveGuides = mapOf(cn.id to guide),
                        liveNowMillis = nowMillis,
                        controlsVisibleChanged = { visibleReported = it },
                    )
                }
            }
        }
        try {
            repeat(10) { scene.render(it * 16_666_667L).close() }
            val allText = texts(scene)
            val allDesc = descriptions(scene)
            assertEquals(true, visibleReported)
            assertTrue("506" in allText, "Channel number visible: $allText")
            assertTrue("Cartoon Network" in allText, "Channel name visible: $allText")
            assertTrue("Kids" in allText, "Channel group visible: $allText")
            assertTrue("Teen Titans Go!" in allText, "Current programme visible: $allText")
            assertTrue("8 min left" in allText, "Remaining time visible: $allText")
            assertTrue(allText.any { it.contains("We Baby Bears") }, "Next programme visible: $allText")
            assertTrue("LIVE" in allText, "LIVE pill visible: $allText")
            assertTrue("Cartoon Network" in allText, "Channel title visible: $allText")
            assertTrue("Provider A" in allText, "Live source switcher visible: $allText")
            assertTrue(allDesc.any { it.contains("Audio and subtitles") }, "Audio & subtitles action visible: $allDesc")
            assertTrue(allDesc.any { it.contains("Fill video") || it.contains("Fit video") }, "Fit action visible: $allDesc")
            assertTrue("Previous channel" in allDesc, "Previous channel action visible: $allDesc")
            assertTrue("Next channel" in allDesc, "Next channel action visible: $allDesc")
            assertFalse("Back 10 seconds" in allDesc, "VOD skip-back omitted on live: $allDesc")
            assertFalse("Forward 10 seconds" in allDesc, "VOD skip-forward omitted on live: $allDesc")
            assertFalse("1×" in allText, "VOD speed selector omitted on live: $allText")
            assertFalse("Next episode" in allText || "Next episode" in allDesc, "VOD next episode omitted on live")
            assertTrue(nodes(scene).none { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("Position") || it.contains("Playback position") } == true
            }, "no seek scrubber on live")
            assertEquals(1, allText.count { it == "Teen Titans Go!" }, "Banner is not double-rendered when controls are visible: $allText")

            val sourceBtn = nodes(scene).single { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Provider A" } == true
            }
            assertTrue(sourceBtn.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(1, choseSources)
        } finally {
            surf.stop()
            scene.close()
        }
    }

    @Test fun phoneLiveControlsShowChannelBannerAndStreamsWithoutSpeedOrScrubber() {
        val timers = TestScope()
        val tuned = mutableListOf<Long>()
        val surf = LiveSurf(timers) { tuned += it.number }.also { it.start(listOf(cn, cnWest), cn.id) }
        val scene = ImageComposeScene(844, 390, Density(1f)) {
            ViptvTheme(television = false, pointer = false) {
                PlayerScreen(
                    input = null,
                    paused = true,
                    toggle = {},
                    observe = {},
                    close = {},
                    title = cn.channel.card,
                    phone = true,
                    chooseSources = {},
                    liveSurf = surf,
                    liveChannel = cn,
                    liveGuides = mapOf(cn.id to guide, cnWest.id to guide.copy(channel_id = cnWest.id)),
                    liveNowMillis = nowMillis,
                )
            }
        }
        try {
            repeat(10) { scene.render(it * 16_666_667L).close() }
            val allText = texts(scene)
            val allDesc = descriptions(scene)
            assertTrue("LIVE" in allText)
            assertTrue("Cartoon Network" in allText, "title visible: $allText")
            assertTrue("506" in allText)
            assertTrue("Teen Titans Go!" in allText)
            assertTrue("Streams" in allText)
            assertTrue("Audio & subtitles" in allText)
            assertTrue(allDesc.any { it.contains("Fill video") || it.contains("Fit video") }, "Fit visible: $allDesc")
            assertTrue("Previous channel" in allDesc, "Previous channel visible: $allDesc")
            assertTrue("Next channel" in allDesc, "Next channel visible: $allDesc")
            assertFalse("1×" in allText)
            assertFalse("Back 10 seconds" in allDesc)
            assertFalse("Forward 10 seconds" in allDesc)
            assertFalse("Next episode" in allText || "Next episode" in allDesc)
            assertTrue(nodes(scene).none { it.config.contains(SemanticsActions.SetProgress) }, "no scrubber on live")

            val next = nodes(scene).single { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("Next channel") } == true
            }
            assertTrue(next.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(cnWest.id, surf.view.shown?.id)
            timers.advanceTimeBy(SurfSettleMillis); timers.runCurrent()
            assertEquals(listOf(cnWest.number), tuned)

            val previous = nodes(scene).single { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.contains("Previous channel") } == true
            }
            assertTrue(previous.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(cn.id, surf.view.shown?.id)
        } finally {
            surf.stop()
            scene.close()
        }
    }
}
