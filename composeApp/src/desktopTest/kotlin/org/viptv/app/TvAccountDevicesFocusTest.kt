package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.features.settings.*
import org.viptv.app.theme.ViptvTheme
import java.io.File
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvAccountDevicesFocusTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val snapshot = AccountDevices(
        account = AccountIdentity("1", "viewer", "Viewer", "member"),
        devices = listOf(
            AccountDevice("tv", "Living room TV", "device", 1791982800, current = true, can_sign_out = false,
                client = "android-tv/1.42.0", can_rename = true),
            AccountDevice("phone", "Phone", "device", 1791896400, current = false, can_sign_out = true,
                client = "android-phone/1.42.0", last_active_at = 1791900000, can_rename = true),
        ),
        can_sign_out_all = true,
        can_sign_out_others = true,
    )
    private val renamed = mutableListOf<Pair<String, String>>()
    private val signedOut = mutableListOf<String>()

    private var focusManager: FocusManager? = null
    private var frame = 0L
    private var shown by mutableStateOf<AccountDevices?>(snapshot)
    private var busy by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var asked = 0

    private fun scene() = ImageComposeScene(1920, 1080, Density(1f)) { ViptvTheme(true) {
        focusManager = LocalFocusManager.current
        TvSettingsFixture(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, null,
            initialSection = TvSettingsSection.Account, account = TvAccountInfo("Viewer", "viewer", "member"),
            accountRequested = {},
            tvDevices = { first, sidebar, scale, back ->
                TvAccountDevices(shown, busy, error, { asked++ }, scale, first, sidebar, back,
                    commands = DeviceCommands(rename = { id, name -> renamed += id to name }, signOut = signedOut::add))
            })
    } }

    @Test fun remoteOpensARowsPanelAndEverySignOutConfirmationStartsOnCancel() = runBlocking {
        val scene = scene()
        try {
            settle(scene)
            assertFocused(scene, "Devices & sessions")
            activate(scene)
            assertFocused(scene, "Living room TV")
            assertTrue(nodes(scene).any { text(it) == "THIS DEVICE" } && nodes(scene).any { text(it) == "OTHER DEVICES" })
            assertTrue(nodes(scene).none { text(it).startsWith("Sign out of all devices") }, "the TV leaves through its own Sign out row")
            press(scene, Key.DirectionDown)
            assertFocused(scene, "Phone")
            assertTrue(text(requireNotNull(focused(scene))).contains("Android · VIPTV 1.42.0"))
            ok(scene)
            assertFocused(scene, "Rename")
            press(scene, Key.DirectionDown)
            assertFocused(scene, "Sign out")
            ok(scene)
            assertFocused(scene, "Cancel")
            assertTrue(nodes(scene).any { text(it).contains("Sign out Phone?") })
            ok(scene)
            assertTrue(signedOut.isEmpty(), "Cancel signs nothing out")
            assertFocused(scene, "Phone")
            press(scene, Key.DirectionDown)
            assertFocused(scene, "Sign out all other devices")
            ok(scene)
            assertFocused(scene, "Cancel")
            press(scene, Key.Back)
            press(scene, Key.DirectionUp)
            press(scene, Key.DirectionUp)
            assertFocused(scene, "Living room TV")
            ok(scene)
            assertFocused(scene, "Rename")
            ok(scene)
            assertTrue(nodes(scene).any { text(it).contains("Rename device") })
            assertTrue(nodes(scene).none { text(it).contains("signed-in phone") }, "no manage-elsewhere hint")
            capture(scene)
        } finally { scene.close() }
    }

    @Test fun retryKeepsTheRemoteUntilTheDevicesArrive() = runBlocking {
        shown = null
        error = "The server did not answer."
        val scene = scene()
        try {
            settle(scene)
            assertFocused(scene, "Devices & sessions")
            ok(scene)
            assertFocused(scene, "Retry")
            for (answer in listOf(null, snapshot)) {
                val before = asked
                press(scene, Key.Enter)
                assertEquals(before + 1, asked)
                busy = true
                error = null
                assertFocused(scene, "Loading…")
                press(scene, Key.Enter)
                assertEquals(before + 1, asked, "a second press asked again")
                busy = false
                shown = answer
                error = "The server did not answer.".takeIf { answer == null }
                assertFocused(scene, if (answer == null) "Retry" else "Living room TV")
            }
        } finally { scene.close() }
    }

    private suspend fun frames(scene: ImageComposeScene) = repeat(20) {
        scene.render((frame + it) * 16_666_667L).close(); delay(4)
    }
    private suspend fun settle(scene: ImageComposeScene) { frames(scene); frame += 20 }
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun text(node: SemanticsNode): String = listOf(
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty(),
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty(),
    ).filter { it.isNotBlank() }.joinToString(" ")
    private fun focused(scene: ImageComposeScene) = scene.semanticsOwners.reversed().firstNotNullOfOrNull { owner ->
        owner.getAllSemanticsNodes(true).singleOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
    }

    private suspend fun assertFocused(scene: ImageComposeScene, label: String) {
        frames(scene); frame += 20
        val now = focused(scene)?.let(::text).orEmpty()
        assertTrue(now.contains(label), "expected focus on $label, was '$now'")
    }
    private suspend fun press(scene: ImageComposeScene, key: Key) {
        val consumed = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        if (!consumed) requireNotNull(focusManager).moveFocus(when (key) {
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            Key.DirectionLeft -> FocusDirection.Left
            else -> FocusDirection.Right
        })
        frames(scene); frame += 20
    }
    private suspend fun ok(scene: ImageComposeScene) {
        val action = focused(scene)?.config?.getOrNull(SemanticsActions.OnClick)?.action
        assertNotNull(action, "the focused control is activatable")
        action(); frames(scene); frame += 20
    }
    private suspend fun activate(scene: ImageComposeScene) {
        scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        frames(scene); frame += 20
        if (focused(scene)?.let(::text)?.contains("Living room TV") == true) return
        val action = focused(scene)?.config?.getOrNull(SemanticsActions.OnClick)?.action
        assertNotNull(action, "the Devices & sessions row is activatable")
        action(); frames(scene); frame += 20
    }
    private fun capture(scene: ImageComposeScene) {
        val directory = System.getenv("VIPTV_ACCOUNT_CAPTURE_DIR") ?: return
        File(directory).mkdirs()
        scene.render(frame * 16_666_667L).use { image ->
            image.encodeToData()!!.use { File(directory, "account-devices-tv.png").writeBytes(it.bytes) }
        }
    }
}