package org.viptv.app

import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.viptv.app.connection.Profile
import org.viptv.app.features.entry.*
import org.viptv.app.state.ProfileSetup
import org.viptv.app.state.ProfileSetupPurpose
import org.viptv.app.state.ProfileSetupStep
import org.viptv.app.theme.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AccountSetupUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val noActions = ProfileSetupActions({}, {}, {}, {}, {})

    @Test fun bothSetupStepsFitPhoneAndShortDesktopWindowsWithoutScrolling() {
        runBlocking { loadAvatarCatalog() }
        for ((size, layout) in listOf((360 to 640) to AvatarPickerLayout.Phone, (1024 to 560) to AvatarPickerLayout.Desktop)) {
            for (step in ProfileSetupStep.entries) {
                val setup = ProfileSetup(ProfileSetupPurpose.FirstProfile, "Ann", step)
                val scene = scene(size.first, size.second) { ProfileSetupScreen(setup, false, null, layout, noActions) }
                try {
                    frames(scene)
                    val labels = if (step == ProfileSetupStep.Name) listOf("Name your profile", "Next") else listOf("Choose an avatar", "Skip", "Done", "Next")
                    labels.forEach { label -> assertTrue(nodes(scene).any { text(it) == label }, "$size $step: $label is drawn") }
                    assertTrue(nodes(scene).none { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }, "$size $step: nothing scrolls")
                    nodes(scene).filter { text(it).isNotEmpty() || it.config.contains(SemanticsActions.OnClick) }.forEach {
                        val box = it.boundsInRoot
                        assertTrue(box.top >= 0f && box.bottom <= size.second + .5f && box.left >= 0f && box.right <= size.first + .5f,
                            "$size $step: '${text(it)}${label(it)}' sits inside the window at $box")
                    }
                } finally { scene.close() }
            }
        }
    }

    @Test fun arrowKeysWalkFromTheGridToTheWorldsAndDownToNext() {
        runBlocking { loadAvatarCatalog() }
        var picked: AvatarPick? = null
        val setup = ProfileSetup(ProfileSetupPurpose.FirstProfile, "Ann", ProfileSetupStep.Avatar)
        val scene = scene(1280, 800) { ProfileSetupScreen(setup, false, null, AvatarPickerLayout.Desktop, ProfileSetupActions({}, { picked = it }, {}, {}, {})) }
        try {
            scene.renderUntil { focusedLabel(scene) == "Creatures 1" }
            press(scene, Key.DirectionUp)
            assertEquals("Creatures", focusedText(scene))
            press(scene, Key.DirectionDown)
            assertEquals("Creatures 1", focusedLabel(scene))
            press(scene, Key.DirectionRight)
            assertEquals("Creatures 2", focusedLabel(scene))
            repeat(4) { press(scene, Key.DirectionDown) }
            assertEquals("Next", focusedText(scene))
            press(scene, Key.DirectionUp)
            press(scene, Key.Enter)
            frames(scene, 20)
            assertEquals("critters", picked?.style)
        } finally { scene.close() }
    }

    @Test fun aMemberWhoCannotAddProfilesIsToldToAskTheOwner() {
        val scene = scene(390, 844) {
            ProfilesScreen(listOf(Profile("1", "Ann", null)), busy = false, error = null, local = false, managing = false, compact = true, desktop = false,
                select = {}, edit = {}, manage = {}, done = {}, create = {}, askOwner = true)
        }
        try {
            frames(scene)
            assertTrue(nodes(scene).any { text(it) == ASK_OWNER_FOR_PROFILES })
        } finally { scene.close() }
    }

    @Test fun createAccountOpensTheFormInTheAppOnPhoneAndDesktop() {
        for (phone in listOf(true, false)) {
            var registered: List<String>? = null
            val scene = scene(if (phone) 390 else 1280, if (phone) 844 else 800) {
                if (phone) MobileSignIn("https://watch.example", false, null, null, { _, _, _ -> }, registerNative = { s, u, n, p -> registered = listOf(s, u, n, p) })
                else DesktopSignIn("https://watch.example", false, null, null, { _, _, _ -> }, registerNative = { s, u, n, p -> registered = listOf(s, u, n, p) })
            }
            try {
                frames(scene)
                assertFalse(nodes(scene).any { text(it) == OPEN_WEB_SIGN_IN }, "phone=$phone: no browser hand-off")
                click(scene, "Create account")
                frames(scene, 20)
                assertTrue(nodes(scene).any { text(it) == CREATE_ACCOUNT_HEADING }, "phone=$phone: the form opens in the app")
                assertTrue(nodes(scene).any { text(it) == "Back to sign in" })
                assertNull(registered)
            } finally { scene.close() }
        }
    }

    @Test fun takenUsernameIsShownOnTheUsernameFieldOnce() {
        val error = androidx.compose.runtime.mutableStateOf<String?>(null)
        var submitted: String? = null
        val scene = scene(390, 844) {
            androidx.compose.foundation.layout.Column {
                AccountForm(false, false, error.value, register = { u, _, _ -> submitted = u; error.value = org.viptv.app.connection.USERNAME_TAKEN })
            }
        }
        try {
            frames(scene)
            val fields = nodes(scene).filter { it.config.contains(SemanticsActions.SetText) }
            listOf("member", "Member", "a long test password", "a long test password").forEachIndexed { index, value ->
                fields[index].config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString(value)); frames(scene)
            }
            click(scene, "Create account")
            frames(scene, 20)
            assertEquals("member", submitted)
            assertEquals(1, nodes(scene).count { text(it) == org.viptv.app.connection.USERNAME_TAKEN })
        } finally { scene.close() }
    }

    private fun scene(width: Int, height: Int, content: @androidx.compose.runtime.Composable () -> Unit) =
        ImageComposeScene(width, height, Density(1f)) { ViptvTheme(pointer = width >= 1000) { Surface(color = Palette.background) { content() } } }
    private fun frames(s: ImageComposeScene, offset: Int = 0) = repeat(16) { s.render((offset + it) * 16_666_667L).close() }
    private fun press(s: ImageComposeScene, key: Key) {
        s.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); s.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp)); frames(s)
    }
    private fun nodes(s: ImageComposeScene) = s.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun flatten(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::flatten)
    private fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    private fun label(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString(" ")
    private fun focused(s: ImageComposeScene) = nodes(s).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    private fun focusedLabel(s: ImageComposeScene) = focused(s)?.let { node -> label(node).ifEmpty { flatten(node).map(::label).firstOrNull { it.isNotEmpty() }.orEmpty() } }
    private fun focusedText(s: ImageComposeScene) = focused(s)?.let { node -> flatten(node).map(::text).firstOrNull { it.isNotEmpty() } }
    private fun click(s: ImageComposeScene, label: String) {
        val node = nodes(s).first { flatten(it).any { child -> text(child) == label } && it.config.contains(SemanticsActions.OnClick) }
        assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
    }
}
