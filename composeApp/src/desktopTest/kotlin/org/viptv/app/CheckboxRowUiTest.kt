package org.viptv.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import org.viptv.app.components.CheckboxRowBoxTag
import org.viptv.app.components.TapTargetMinimum
import org.viptv.app.connection.AccountPasskey
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.connection.AddonTrackingOverlap
import org.viptv.app.connection.PasskeyAccount
import org.viptv.app.connection.PasskeyAuthenticator
import org.viptv.app.connection.PasskeySecurity
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.connection.StremioCompletion
import org.viptv.app.connection.StremioImportTransport
import org.viptv.app.connection.StremioPreview
import org.viptv.app.connection.StremioReview
import org.viptv.app.features.entry.DeviceApprovalPage
import org.viptv.app.features.entry.NEW_ACCOUNT_RECOVERY
import org.viptv.app.features.entry.RecoveryCodesScreen
import org.viptv.app.features.settings.AccountConfirmations
import org.viptv.app.features.settings.AddonInstallForm
import org.viptv.app.features.settings.NewRecoveryCodeScreen
import org.viptv.app.features.settings.PasskeyCopy
import org.viptv.app.features.settings.PasskeySettingsModel
import org.viptv.app.features.settings.PasskeysContent
import org.viptv.app.features.settings.SourceIntegrationForm
import org.viptv.app.features.settings.StremioImportScreen
import org.viptv.app.features.settings.WATCH_ACTIVITY_CHECKBOX_LABEL
import org.viptv.app.features.settings.WATCH_ACTIVITY_HEADING
import org.viptv.app.features.settings.WATCH_ACTIVITY_OVERLAP_OPT_IN
import org.viptv.app.features.settings.XtreamDraft
import org.viptv.app.features.settings.XtreamFormFields
import org.viptv.app.features.settings.XtreamFormMode
import org.viptv.app.features.settings.recoveryCodeSavedLabel
import org.viptv.app.features.settings.saveRecoveryCodeBody
import org.viptv.app.state.DeviceApprovalController
import org.viptv.app.state.NewRecoveryCode
import org.viptv.app.state.StremioImportSession
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class CheckboxRowUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private data class Layout(val width: Int, val height: Int, val pointer: Boolean, val fontScale: Float = 1f)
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
        val client = deviceApprovalClient(clock)
        val controller = DeviceApprovalController(clock.scope, connectionFactory = {
            RemoteConnection("https://watch.example", store, client, browserMode = true)
        })
        Harness(clock, layout) {
            DeviceApprovalPage(compact = layout.width < 640, controller = controller, create = true)
        }.use { ui ->
            ui.openDeviceRecovery()
            ui.checks("I saved my recovery code", ToggleableState.Off)
        }
    }

    @Test fun passkeysTurnOnRowTogglesFromItsTextAndSpace() = eachLayout { layout ->
        val clock = ControllerClock()
        val model = passkeyModel(clock)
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

    @Test fun everyCheckboxRowSharesTheTextEdgeAndGapOnPhone() = checkAllScreens(Layout(390, 1800, false))

    @Test fun everyCheckboxRowSharesTheTextEdgeAndGapOnDesktop() = checkAllScreens(Layout(1280, 1200, true))

    @Test fun everyCheckboxRowSharesTheTextEdgeAndGapOnPhoneAtLargeText() = checkAllScreens(Layout(390, 1800, false, 1.5f))

    @Test fun everyCheckboxRowSharesTheTextEdgeAndGapOnDesktopAtLargeText() = checkAllScreens(Layout(1280, 1200, true, 1.5f))

    private fun checkAllScreens(layout: Layout) {
        for (screen in AlignedScreen.entries) openAlignedScreen(screen, layout) { ui ->
            for (label in screen.rows) ui.assertAligned(label, screen.neighbour)
        }
    }

    private enum class AlignedScreen(val neighbour: String, val rows: List<String>) {
        NewRecoveryCode(saveRecoveryCodeBody, listOf(recoveryCodeSavedLabel)),
        RecoveryCodes("Save your recovery code", listOf("I saved my recovery code")),
        DeviceApproval(NEW_ACCOUNT_RECOVERY, listOf("I saved my recovery code")),
        Passkeys(PasskeyCopy.turnOnBody, listOf("I have my recovery code saved")),
        SourceIntegrationProviders("Content filtering", listOf("VidLink 2", "Ace Movies")),
        SourceIntegrationAdult("Content filtering", listOf("Hide adult / XXX content")),
        XtreamAvailable("Available content", listOf("Connection enabled", "Live TV", "Movies", "Series")),
        XtreamAdult("Available content", listOf("Hide adult / XXX content")),
        AddonTracking(WATCH_ACTIVITY_HEADING, listOf(WATCH_ACTIVITY_CHECKBOX_LABEL, WATCH_ACTIVITY_OVERLAP_OPT_IN)),
        StremioImport("Preview first. Nothing is saved until you confirm the import.", listOf("My List", "Watch history and resume")),
    }

    private fun openAlignedScreen(screen: AlignedScreen, layout: Layout, inspect: (Harness) -> Unit) {
        val clock = ControllerClock()
        when (screen) {
            AlignedScreen.NewRecoveryCode -> Harness(clock, layout) {
                var saved by remember { mutableStateOf(false) }
                NewRecoveryCodeScreen(NewRecoveryCode(kit, saved = saved), compact = layout.width < 640,
                    savedChanged = { saved = it }, done = {})
            }.use(inspect)
            AlignedScreen.RecoveryCodes -> Harness(clock, layout) {
                RecoveryCodesScreen(kit, busy = false, error = null, proceed = {}, signIn = {})
            }.use(inspect)
            AlignedScreen.DeviceApproval -> {
                val controller = DeviceApprovalController(clock.scope) {
                    RemoteConnection("https://watch.example", store, deviceApprovalClient(clock), browserMode = true)
                }
                Harness(clock, layout) {
                    DeviceApprovalPage(compact = layout.width < 640, controller = controller, create = true)
                }.use { ui ->
                    ui.openDeviceRecovery()
                    inspect(ui)
                }
            }
            AlignedScreen.Passkeys -> {
                val model = passkeyModel(clock)
                Harness(clock, layout) { PasskeysContent(model, compact = layout.width < 640) }.use(inspect)
            }
            AlignedScreen.SourceIntegrationProviders -> Harness(clock, layout) {
                SourceIntegrationForm(integrationSchema(listOf(
                    SourceProviderChoice("vidlink2", "VidLink 2"), SourceProviderChoice("acermovies", "Ace Movies"))),
                    busy = false, error = null, dismiss = {}, save = {})
            }.use(inspect)
            AlignedScreen.SourceIntegrationAdult -> Harness(clock, layout) {
                SourceIntegrationForm(integrationSchema(), busy = false, error = null, dismiss = {}, save = {})
            }.use(inspect)
            AlignedScreen.XtreamAvailable -> Harness(clock, layout) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    XtreamFormFields(XtreamFormMode.Create, XtreamDraft(XtreamFormMode.Create, null), busy = false, error = null)
                }
            }.use(inspect)
            AlignedScreen.XtreamAdult -> Harness(clock, layout) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    XtreamFormFields(XtreamFormMode.Create, XtreamDraft(XtreamFormMode.Create, null), busy = false, error = null)
                }
            }.use(inspect)
            AlignedScreen.AddonTracking -> Harness(clock, layout) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    AddonInstallForm(address = rememberTextFieldState("https://fixture.example/manifest.json"), busy = false,
                        install = {}, compact = layout.width < 640, preview = trackingPreview(),
                        allowTracking = false, onAllowTrackingChange = {}, overlapOptIn = false, onOverlapOptInChange = {})
                }
            }.use(inspect)
            AlignedScreen.StremioImport -> {
                val session = StremioImportSession(clock.scope, NoStremioImport, "2", "Synthetic profile", false)
                Harness(clock, layout) {
                    StremioImportScreen(session, "Synthetic profile", compact = layout.width < 640)
                }.use(inspect)
            }
        }
    }

    private fun integrationSchema(providers: List<SourceProviderChoice> = emptyList()) = SourceIntegrationSchema(
        "m3u", "M3U playlist", "Ready", runtime_enabled = true, provider_choices = providers)

    private fun trackingPreview() = AddonInstallPreview(
        address = "https://fixture.example/manifest.json", name = "Fixture Tracker", id = "fixture",
        resources = listOf("player", "library"), tracking = true, events = listOf("player", "library"),
        consentRequired = true, canInstall = true,
        overlap = AddonTrackingOverlap(provider = "fixture", providerName = "Fixture Tracker", linked = true))

    private fun passkeyModel(clock: ControllerClock): PasskeySettingsModel {
        val model = PasskeySettingsModel(FakePasskeyAccount(), FakePasskeyAuthenticator(), clock.scope, AccountConfirmations())
        model.load()
        clock.until("the passkey security") { model.security != null }
        model.requestSwitch()
        assertTrue(model.turningOn)
        return model
    }

    private fun deviceApprovalClient(clock: ControllerClock) = clock.server { request ->
        when (request.url.encodedPath) {
            "/api/auth/status" -> json("""{"authenticated":false}""")
            "/api/auth/register" -> json("""{"csrf_token":"c1","recovery_codes":["kx7q-29fm"]}""")
            else -> respond("{}", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "application/json"))
        }
    }

    private object NoStremioImport : StremioImportTransport {
        override suspend fun preview(profile: String, email: String, password: String, library: Boolean, progress: Boolean): StremioPreview = error("unused")
        override suspend fun review(profile: String, preview: String, addons: List<String>, expectedRevision: Long): StremioReview = error("unused")
        override suspend fun apply(profile: String, preview: String, excluded: List<String>, revision: Long): StremioCompletion = error("unused")
        override suspend fun discard(profile: String, preview: String) = Unit
    }

    private fun eachLayout(check: (Layout) -> Unit) = layouts.forEach(check)

    private fun MockRequestHandleScope.json(body: String) =
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))

    private class Harness(val clock: ControllerClock, layout: Layout, content: @Composable () -> Unit) : AutoCloseable {
        private val pointer = layout.pointer
        private var frame = 0L
        val scene = uiScene(layout.width, layout.height, Density(1f, layout.fontScale)) {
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

        fun openDeviceRecovery() {
            await("the create form") { hasText("Create account") }
            val values = listOf("member", "Member", "a long test password", "a long test password")
            values.forEachIndexed { index, value ->
                val field = nodes().filter { it.config.contains(SemanticsActions.SetText) }[index]
                assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
                frames()
            }
            val create = rowWithText("Create account").first { it.config.contains(SemanticsActions.OnClick) }
            assertTrue(create.config[SemanticsActions.OnClick].action!!.invoke())
            await("the recovery code row") { hasText("I saved my recovery code") }
        }

        fun assertAligned(label: String, neighbour: String) {
            val row = row(label)
            val box = nodes(merging = false).singleOrNull { node ->
                node.config.getOrNull(SemanticsProperties.TestTag) == CheckboxRowBoxTag && inside(node, row)
            } ?: fail("no checkbox box for '$label'")
            val labelNode = nodes(merging = false).filter { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } && inside(node, row)
            }.minByOrNull { it.size.width * it.size.height } ?: fail("no text node for '$label'")
            val neighbourNode = nodes(merging = false).firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == neighbour }
            } ?: fail("no neighbouring text '$neighbour' for '$label'")
            val boxLeft = box.positionInRoot.x
            assertEquals(neighbourNode.positionInRoot.x, boxLeft, 1f, "'$label' box starts at the text edge of '$neighbour'")
            assertEquals(12f, labelNode.positionInRoot.x - (boxLeft + box.size.width), 0.5f, "'$label' sits 12dp after its box")
            assertTrue(boxLeft >= row.positionInRoot.x + 8f, "'$label' box is inset from the row shape")
            assertTrue(box.positionInRoot.y >= row.positionInRoot.y + 1f, "'$label' box clears the row shape top")
            assertTrue(box.positionInRoot.y + box.size.height <= row.positionInRoot.y + row.size.height - 1f,
                "'$label' box clears the row shape bottom")
            assertTrue(row.size.height >= TapTargetMinimum.value, "'$label' row is at least ${TapTargetMinimum.value}dp tall")
        }

        private fun inside(node: SemanticsNode, row: SemanticsNode): Boolean {
            val x = node.positionInRoot.x + node.size.width / 2f
            val y = node.positionInRoot.y + node.size.height / 2f
            return x >= row.positionInRoot.x && x <= row.positionInRoot.x + row.size.width &&
                y >= row.positionInRoot.y && y <= row.positionInRoot.y + row.size.height
        }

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
