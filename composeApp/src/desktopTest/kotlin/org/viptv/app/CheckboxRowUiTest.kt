package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.viptv.app.components.TapTargetMinimum
import org.viptv.app.connection.AccountPasskey
import org.viptv.app.connection.PasskeyAccount
import org.viptv.app.connection.PasskeyAuthenticator
import org.viptv.app.connection.PasskeySecurity
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.features.entry.DeviceApprovalPage
import org.viptv.app.features.entry.RecoveryCodesScreen
import org.viptv.app.features.settings.AccountConfirmations
import org.viptv.app.features.settings.NewRecoveryCodeScreen
import org.viptv.app.features.settings.PasskeySettingsModel
import org.viptv.app.features.settings.PasskeysContent
import org.viptv.app.features.settings.SourceIntegrationForm
import org.viptv.app.features.settings.XtreamDraft
import org.viptv.app.features.settings.XtreamFormFields
import org.viptv.app.features.settings.XtreamFormMode
import org.viptv.app.features.settings.recoveryCodeSavedLabel
import org.viptv.app.state.DeviceApprovalController
import org.viptv.app.state.NewRecoveryCode
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class CheckboxRowUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private data class Layout(val width: Int, val height: Int, val pointer: Boolean)
    private val layouts = listOf(Layout(390, 1000, false), Layout(1280, 900, true))
    private val kit = RecoveryKit(listOf("K7QX-2M9D-WF4R-8HTN"), recovered = false)
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    @Test fun newRecoveryCodeRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        Harness(clock, layout) {
            var saved by remember { mutableStateOf(false) }
            NewRecoveryCodeScreen(NewRecoveryCode(kit, saved = saved), compact = layout.width < 640,
                savedChanged = { saved = it }, done = {})
        }.use { ui -> ui.checks(recoveryCodeSavedLabel, ToggleableState.Off) }
    }

    @Test fun recoveryCodesRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        Harness(clock, layout) {
            RecoveryCodesScreen(kit, busy = false, error = null, proceed = {}, signIn = {})
        }.use { ui -> ui.checks("I saved my recovery code", ToggleableState.Off) }
    }

    @Test fun deviceApprovalRecoveryRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val client = clock.server { request ->
            when (request.url.encodedPath) {
                "/api/auth/status" -> json("""{"authenticated":false}""")
                "/api/auth/register" -> json("""{"csrf_token":"c1","recovery_codes":["kx7q-29fm"]}""")
                else -> respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        val controller = DeviceApprovalController(clock.scope, connectionFactory = {
            RemoteConnection("https://watch.example", store, client, browserMode = true)
        })
        Harness(clock, layout) {
            DeviceApprovalPage(compact = layout.width < 640, controller = controller, create = true)
        }.use { ui ->
            ui.await("the create form") { ui.hasText("Create account") }
            val values = listOf("member", "Member", "a long test password", "a long test password")
            values.forEachIndexed { index, value ->
                val field = ui.nodes().filter { it.config.contains(SemanticsActions.SetText) }[index]
                assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
                ui.frames()
            }
            val create = ui.rowWithText("Create account").first { it.config.contains(SemanticsActions.OnClick) }
            assertTrue(create.config[SemanticsActions.OnClick].action!!.invoke())
            ui.await("the recovery code row") { ui.hasText("I saved my recovery code") }
            ui.checks("I saved my recovery code", ToggleableState.Off)
        }
    }

    @Test fun passkeysTurnOnRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val model = PasskeySettingsModel(FakePasskeyAccount(), FakePasskeyAuthenticator(), clock.scope, AccountConfirmations())
        model.load()
        clock.until("the passkey security") { model.security != null }
        model.requestSwitch()
        assertTrue(model.turningOn)
        Harness(clock, layout) {
            PasskeysContent(model, compact = layout.width < 640)
        }.use { ui -> ui.checks("I have my recovery code saved", ToggleableState.Off) }
    }

    @Test fun sourceIntegrationProviderRowsToggleFromTheirTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val schema = SourceIntegrationSchema("m3u", "M3U playlist", "Ready", runtime_enabled = true,
            provider_choices = listOf(SourceProviderChoice("vidlink2", "VidLink 2"), SourceProviderChoice("acermovies", "Ace Movies")))
        Harness(clock, layout) {
            SourceIntegrationForm(schema, busy = false, error = null, dismiss = {}, save = {})
        }.use { ui ->
            ui.checks("VidLink 2", ToggleableState.On, extraText = true)
            ui.checks("Ace Movies", ToggleableState.Off, extraText = true)
        }
    }

    @Test fun sourceIntegrationAdultFilterRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val schema = SourceIntegrationSchema("m3u", "M3U playlist", "Ready", runtime_enabled = true)
        Harness(clock, layout) {
            SourceIntegrationForm(schema, busy = false, error = null, dismiss = {}, save = {})
        }.use { ui -> ui.checks("Hide adult / XXX content", ToggleableState.On, extraText = true) }
    }

    @Test fun xtreamAvailableContentRowsToggleFromTheirTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val draft = XtreamDraft(XtreamFormMode.Create, null)
        Harness(clock, layout) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                XtreamFormFields(XtreamFormMode.Create, draft, busy = false, error = null)
            }
        }.use { ui ->
            for (label in listOf("Connection enabled", "Live TV", "Movies", "Series")) {
                ui.checks(label, ToggleableState.On)
            }
        }
    }

    @Test fun xtreamAdultFilterRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val draft = XtreamDraft(XtreamFormMode.Create, null)
        Harness(clock, layout) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                XtreamFormFields(XtreamFormMode.Create, draft, busy = false, error = null)
            }
        }.use { ui -> ui.checks("Hide adult / XXX content", ToggleableState.On, extraText = true) }
    }

    @Test fun disabledRowsAreDisabledAsAWhole() {
        val layout = Layout(390, 1000, false)
        ControllerClock().let { clock ->
            Harness(clock, layout) {
                RecoveryCodesScreen(kit, busy = true, error = null, proceed = {}, signIn = {})
            }.use { ui -> ui.assertDisabledRow("I saved my recovery code", ToggleableState.Off) }
        }
        ControllerClock().let { clock ->
            val schema = SourceIntegrationSchema("m3u", "M3U playlist", "Ready", runtime_enabled = true,
                provider_choices = listOf(SourceProviderChoice("vidlink2", "VidLink 2")))
            Harness(clock, layout) {
                SourceIntegrationForm(schema, busy = true, error = null, dismiss = {}, save = {})
            }.use { ui ->
                ui.assertDisabledRow("VidLink 2", ToggleableState.On)
                ui.assertDisabledRow("Hide adult / XXX content", ToggleableState.On)
            }
        }
        ControllerClock().let { clock ->
            val draft = XtreamDraft(XtreamFormMode.Create, null)
            Harness(clock, layout) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    XtreamFormFields(XtreamFormMode.Create, draft, busy = true, error = null)
                }
            }.use { ui ->
                ui.assertDisabledRow("Live TV", ToggleableState.On)
                ui.assertDisabledRow("Hide adult / XXX content", ToggleableState.On)
            }
        }
    }

    private fun eachLayout(check: (Layout) -> Unit) = layouts.forEach(check)

    private fun MockRequestHandleScope.json(body: String) =
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))

    private class Harness(val clock: ControllerClock, layout: Layout, content: @Composable () -> Unit) : AutoCloseable {
        private val pointer = layout.pointer
        private var frame = 0L
        val scene = uiScene(layout.width, layout.height, Density(1f)) {
            ViptvTheme(pointer = layout.pointer) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) { content() }
            }
        }

        init { frames(20) }

        fun frames(count: Int = 12) = repeat(count) {
            clock.settle()
            scene.renderFrame(frame++ * FRAME_NANOS)
            clock.pass(FRAME)
        }

        fun await(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { what }, condition = condition)
            frames(4)
        }

        fun nodes(merging: Boolean = true): List<SemanticsNode> =
            scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(merging) }

        fun rowWithText(label: String): List<SemanticsNode> = nodes().filter { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        }

        fun hasText(label: String): Boolean = rowWithText(label).isNotEmpty()

        fun findRow(label: String): SemanticsNode? = nodes().firstOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox &&
                node.config.contains(SemanticsProperties.ToggleableState) &&
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
        }

        fun row(label: String): SemanticsNode = findRow(label)
            ?: fail("no checkbox row named '$label' among ${nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.map { text -> text.text } }}")

        fun state(label: String): ToggleableState? = row(label).config.getOrNull(SemanticsProperties.ToggleableState)

        private fun textBounds(label: String): Rect {
            val bounds = row(label).boundsInWindow
            return nodes(merging = false).filter { node ->
                val center = node.boundsInWindow.center
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } &&
                    node.boundsInWindow.width > 0f && node.boundsInWindow.height > 0f &&
                    center.x >= bounds.left && center.x <= bounds.right && center.y >= bounds.top && center.y <= bounds.bottom
            }.minByOrNull { it.boundsInWindow.width * it.boundsInWindow.height }?.boundsInWindow
                ?: fail("no text bounds for '$label'")
        }

        fun pressText(label: String) {
            val at = textBounds(label).center
            val type = if (pointer) PointerType.Mouse else PointerType.Touch
            val button = if (pointer) PointerButton.Primary else null
            val millis = frame * FRAME_NANOS / 1_000_000L
            if (pointer) scene.sendPointerEvent(PointerEventType.Move, at, type = type, timeMillis = millis)
            scene.sendPointerEvent(PointerEventType.Press, at, type = type, button = button, timeMillis = millis)
            frames(2)
            scene.sendPointerEvent(PointerEventType.Release, at, type = type, button = button, timeMillis = frame * FRAME_NANOS / 1_000_000L)
            frames(4)
        }

        private fun focus(label: String) {
            frames()
            repeat(80) {
                if (row(label).config.getOrNull(SemanticsProperties.Focused) == true) return
                if (it == 0) row(label).config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
                else {
                    scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown))
                    scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp))
                }
                frames(2)
            }
            fail("the '$label' checkbox row never took focus")
        }

        private fun space() {
            scene.sendKeyEvent(KeyEvent(Key.Spacebar, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Spacebar, KeyEventType.KeyUp))
            frames(4)
        }

        fun assertRow(label: String, initial: ToggleableState, extraText: Boolean = false) {
            val node = row(label)
            assertEquals(Role.Checkbox, node.config.getOrNull(SemanticsProperties.Role), "'$label' has the checkbox role")
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            assertTrue(label in texts, "'$label' names its row: $texts")
            if (!extraText) assertEquals(listOf(label), texts, "'$label' is the row's whole name")
            assertEquals(initial, node.config.getOrNull(SemanticsProperties.ToggleableState), "'$label' starts $initial")
            assertTrue(node.boundsInWindow.height >= TapTargetMinimum.value,
                "'$label' row is at least ${TapTargetMinimum.value}dp tall: ${node.boundsInWindow}")
        }

        fun checks(label: String, initial: ToggleableState, extraText: Boolean = false) {
            assertRow(label, initial, extraText)
            focus(label)
            space()
            assertEquals(initial.flipped(), state(label), "Space toggles '$label'")
            pressText(label)
            assertEquals(initial, state(label), "clicking the text toggles '$label'")
        }

        fun assertDisabledRow(label: String, initial: ToggleableState) {
            val node = row(label)
            assertTrue(node.config.contains(SemanticsProperties.Disabled), "'$label' row is disabled as a whole")
            assertEquals(initial, node.config.getOrNull(SemanticsProperties.ToggleableState), "'$label' starts $initial")
            pressText(label)
            assertEquals(initial, state(label), "a disabled '$label' row ignores a click on its text")
        }

        private fun ToggleableState.flipped() = if (this == ToggleableState.On) ToggleableState.Off else ToggleableState.On

        override fun close() {
            scene.close()
            clock.close()
        }
    }

    private class FakePasskeyAccount : PasskeyAccount {
        override suspend fun security(): PasskeySecurity? = PasskeySecurity(
            passkeys = listOf(AccountPasskey("k1", "Laptop", true, 100, null)),
            passwordLogin = true, recoveryCodeSet = true)
        override suspend fun stepUpWithPasskey(authenticator: PasskeyAuthenticator) = Unit
        override suspend fun register(authenticator: PasskeyAuthenticator, name: String): AccountPasskey = error("unused")
        override suspend fun rename(id: String, name: String): AccountPasskey = error("unused")
        override suspend fun remove(id: String) = Unit
        override suspend fun setPasswordLogin(enabled: Boolean, password: String?) = Unit
    }

    private class FakePasskeyAuthenticator : PasskeyAuthenticator {
        override val available = true
        override suspend fun create(publicKey: JsonObject): JsonObject = buildJsonObject { put("id", "cred") }
        override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = buildJsonObject { put("id", "cred") }
        override fun suggestedName() = "Test device"
    }
}
