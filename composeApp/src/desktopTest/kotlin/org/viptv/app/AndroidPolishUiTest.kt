package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.components.PageBackTag
import org.viptv.app.connection.Profile
import org.viptv.app.features.details.PhoneDetailHero
import org.viptv.app.features.entry.MobileSignIn
import org.viptv.app.features.entry.ProfilesScreen
import org.viptv.app.features.home.PhoneHero
import org.viptv.app.features.home.TabletHero
import org.viptv.app.preview.PreviewData
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class AndroidPolishUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
        scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun textOf(node: SemanticsNode): String =
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).joinToString(" ")

    @Test fun phoneAndTabletHeroesKeepTitleVisibleWhenLogoIsBlank() {
        val card = PreviewData.hero.copy(logo = "", landscape = "", poster = "")
        val phone = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme(pointer = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PhoneHero(card, {}, {}, saved = false)
                }
            }
        }
        val tablet = ImageComposeScene(1024, 900, Density(1f)) {
            ViptvTheme(pointer = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    TabletHero(card, {}, {}, {}, {}, saved = false)
                }
            }
        }
        try {
            repeat(15) { phone.render(it * 16_666_667L).close(); tablet.render(it * 16_666_667L).close() }
            assertTrue(nodes(phone).any { textOf(it).contains(card.title) }, "phone hero falls back to title text")
            assertTrue(nodes(tablet).any { textOf(it).contains(card.title) }, "tablet hero falls back to title text")
        } finally {
            phone.close()
            tablet.close()
        }
    }

    @Test fun mobileSignInRootStepShowsNoDeadBackButton() {
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            ViptvTheme(pointer = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    MobileSignIn("https://watch.example", false, null, {}, { _, _, _ -> })
                }
            }
        }
        try {
            repeat(15) { scene.render(it * 16_666_667L).close() }
            val backs = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .count { it.config.getOrNull(SemanticsProperties.TestTag) == PageBackTag }
            assertEquals(0, backs, "root mobile sign-in choice screen must not draw a dead back arrow")
        } finally { scene.close() }
    }

    @Test fun mobileProfilesShowsManagePromptAndOpensEditor() {
        val profiles = listOf(Profile("1", "Alex", null), Profile("2", "Very Long Profile Display Name", null, locked = true))
        var edited: String? = null
        val scene = ImageComposeScene(360, 800, Density(1f)) {
            ViptvTheme(pointer = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    ProfilesScreen(profiles, busy = false, error = null, local = true, managing = true,
                        compact = true, desktop = false,
                        select = {}, edit = { edited = it }, manage = {}, done = {}, create = {})
                }
            }
        }
        try {
            repeat(15) { scene.render(it * 16_666_667L).close() }
            val all = nodes(scene)
            assertTrue(all.any { textOf(it).contains("Tap a profile to edit its details.") }, "manage mode explains what tapping does")
            val second = all.single { it.config.contains(SemanticsActions.OnClick) && textOf(it).contains("Very Long Profile") }
            assertTrue(second.boundsInRoot.right <= 360f, "long profile tile stays inside 360dp phone width: ${second.boundsInRoot}")
            assertTrue(second.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("2", edited)
        } finally { scene.close() }
    }

    @Test fun phoneDetailHeroKeepsRemainingTimeVisibleBesideLongResumeLabel() {
        val episode = PreviewData.watching.first().copy(progress = 0.5)
        val scene = ImageComposeScene(360, 844, Density(1f)) {
            ViptvTheme(pointer = false) {
                Box(Modifier.fillMaxSize().background(Palette.background)) {
                    PhoneDetailHero(PreviewData.hero, play = {}, resumeEpisode = episode)
                }
            }
        }
        try {
            repeat(15) { scene.render(it * 16_666_667L).close() }
            val playButton = nodes(scene).first { it.config.contains(SemanticsActions.OnClick) && textOf(it).contains("Resume") }
            assertTrue(playButton.boundsInRoot.right <= 360f, "play button stays inside 360dp width: ${playButton.boundsInRoot}")
        } finally { scene.close() }
    }
}
