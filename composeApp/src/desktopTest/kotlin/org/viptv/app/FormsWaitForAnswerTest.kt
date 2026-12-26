@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.Gateway
import org.viptv.app.connection.GatewaySnapshot
import org.viptv.app.connection.KidsPolicy
import org.viptv.app.connection.LiveCategoryRuleItem
import org.viptv.app.connection.Profile
import org.viptv.app.connection.ServerProfile
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.entry.AvatarPickerLayout
import org.viptv.app.features.entry.ProfileEditScreen
import org.viptv.app.features.live.LiveOrganizeScreen
import org.viptv.app.features.settings.GatewaySettings
import org.viptv.app.features.settings.KidsPolicyDialog
import org.viptv.app.features.settings.ProfileDialogs
import org.viptv.app.features.settings.ProfileDialogsContent
import org.viptv.app.features.settings.ProfilePageActions
import org.viptv.app.features.settings.ProfilePageValues
import org.viptv.app.features.settings.SourceIntegrationSettings
import org.viptv.app.features.settings.TvKidsPolicyDialog
import org.viptv.app.features.settings.TvProfileDialogsContent
import org.viptv.app.features.settings.TvSourceIntegrations
import org.viptv.app.features.settings.rememberProfileDialogs
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.LiveOrganizeState
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.PROFILE_LIMITS
import org.viptv.app.state.PROFILE_PIN
import org.viptv.app.state.PROFILE_RENAME
import org.viptv.app.state.PendingMutations
import org.viptv.app.state.gatewayGrantTarget
import org.viptv.app.state.gatewayTarget
import org.viptv.app.state.liveCategoryCreateTarget
import org.viptv.app.state.liveCategoryRenameTarget
import org.viptv.app.state.preferenceTarget
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.state.xtreamFormTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestTimeout(180)
@RunWith(CaseRunner::class)
class FormsWaitForAnswerTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private enum class After { Gone, Emptied, Stays }

    private class Answer(private val target: MutationTarget) {
        var mutations by mutableStateOf(PendingMutations())
            private set
        var saves by mutableStateOf(0L)
            private set
        val sent = mutableListOf<List<String>>()
        private var saved: () -> Unit = {}
        val busy get() = mutations.isPending(target)
        val failure get() = mutations.failure(target)

        fun send(vararg values: String, done: () -> Unit = {}) {
            sent += values.toList()
            saved = done
            mutations = mutations.starting(target)
        }

        fun refuse() { mutations = mutations.refused(target, REASON) }

        fun accept() {
            saved()
            saves++
            mutations = mutations.settled(target)
        }
    }

    private class Form(val name: String, val surface: TestSurface, val target: MutationTarget, val open: List<String>, val typed: Map<Int, String>,
        val press: String, val running: String?, val sends: List<String>, val after: After, val content: @Composable (Answer) -> Unit)

    private val xtream = XtreamConnection(1, "Fixture lineup", XtreamScopes(true, true, true, true), true, XtreamRefresh("succeeded", null))
    private val login = mapOf(0 to "Garage", 1 to "https://garage.example:8080", 2 to "viewer", 3 to "fixture-password")
    private val gateway = Gateway("g1", "Den gateway", "https://gateway.example/", "den", 100, enabled = true, revision = 1, can_manage = true)
    private val category = LiveCategoryRuleItem("xtream:1", "Alpha", "c1", "US Sports", channelCount = 115, isAdult = false, hidden = false)
    private val viewer = Profile("1", "Viewer", null)
    private val organizer = TestSurface("desktop-tall", 1280, 1600, 1f, FormFactor.Pointer)

    private fun sources(surface: TestSurface): List<Form> {
        val content: @Composable (Answer) -> Unit = { answer ->
            val create: (String, String, String, String, XtreamScopes, () -> Unit) -> Unit =
                { name, url, user, password, _, saved -> answer.send(name, url, user, password, done = saved) }
            val update: (Long, String, XtreamScopes, () -> Unit) -> Unit = { _, name, _, saved -> answer.send(name, done = saved) }
            val replace: (Long, String, () -> Unit) -> Unit = { _, password, saved -> answer.send(password, done = saved) }
            if (surface.television) TvSourceIntegrations(SourceIntegrationSnapshot(emptyList()), true, false, null, {}, { _, _, _ -> }, {},
                surface.widthDp / 1920f, remember { FocusRequester() }, remember { FocusRequester() }, profileName = "Sam", canManage = true,
                serverMode = true, connections = listOf(xtream), connectionsError = null, defaultLive = null, notice = null, xtreamCanManage = true, manageNote = "",
                createXtream = create, updateXtream = update, replacePassword = replace, sync = {}, check = {}, setDefault = {}, removeXtream = {})
            else SourceIntegrationSettings(SourceIntegrationSnapshot(emptyList()), true, false, null, true, listOf(xtream), null, {}, { _, _, _ -> }, {},
                createXtream = create, updateXtream = update, replaceXtreamPassword = replace)
        }
        val remote = surface.television
        val running = "Saving…".takeUnless { remote }
        return listOf(
            Form("a new Xtream login", surface, xtreamFormTarget(null), listOf("Add Xtream account"), login, "Add connection", running,
                login.values.toList(), After.Gone, content),
            Form("an Xtream name", surface, xtreamFormTarget(1), if (remote) listOf("Fixture lineup", "Edit name and content") else listOf("Edit"),
                mapOf(0 to "Den lineup"), if (remote) "Save" else "Save connection", running, listOf("Den lineup"), After.Gone, content),
            Form("an Xtream password", surface, xtreamFormTarget(1), if (remote) listOf("Fixture lineup", "Replace password") else listOf("Password"),
                mapOf(0 to "fixture-password"), if (remote) "Save" else "Replace password", running, listOf("fixture-password"), After.Gone, content),
        )
    }

    private fun profileEditor(surface: TestSurface): List<Form> {
        val content: @Composable (Answer) -> Unit = { answer ->
            ProfileEditScreen(viewer, 2, false, null, surface.compact, {}, { name, _ -> answer.send(name) }, { _, pin -> answer.send(pin) },
                { _, _, _ -> }, { answer.send("delete") }, television = surface.television)
        }
        val inline = !surface.compact && !surface.television
        fun form(name: String, target: String, open: List<String>, typed: Map<Int, String>, press: String, running: String, sends: String) =
            Form("the profile editor's $name", surface, profileMutationTarget(target), open, typed, press, running, listOf(sends), After.Stays, content)
        return listOf(
            form("name", PROFILE_RENAME, if (inline) emptyList() else listOf("Name"), mapOf(0 to "Robin"),
                if (inline) "Save name" else "Save", "Saving…", "Robin"),
            form("PIN", PROFILE_PIN, if (inline) emptyList() else listOf("Profile lock"), mapOf((if (inline) 1 else 0) to "4821"),
                if (inline) "Save PIN" else "Save", "Saving…", "4821"),
            form("deletion", PROFILE_DELETE, listOf("Delete profile"), emptyMap(), if (surface.television) "Delete profile" else "Delete",
                "Deleting…", "delete"),
        )
    }

    private fun profileSettings(surface: TestSurface): List<Form> {
        fun form(name: String, target: String, typed: Map<Int, String>, open: List<String>, sends: List<String>,
            show: ProfileDialogs.() -> Unit) =
            Form("the settings page's $name", surface, profileMutationTarget(target), open, typed, "Save", "Saving…", sends, After.Gone) { answer ->
                val dialogs = rememberProfileDialogs("1", answer.saves)
                LaunchedEffect(Unit) { dialogs.show() }
                val values = ProfilePageValues(viewer, local = false, policy = parentKids(movie = "PG"))
                val actions = ProfilePageActions(rename = { typedName, _, _ -> answer.send(typedName) },
                    maturity = { movie, series, unrated, _ -> answer.send("$movie", "$series", "$unrated") })
                if (surface.television) TvProfileDialogsContent(dialogs, values, answer.busy, answer.failure, actions, surface.widthDp / 1920f)
                else ProfileDialogsContent(dialogs, values, answer.busy, answer.failure, actions, AvatarPickerLayout.Phone)
            }
        return listOf(
            form("name", PROFILE_RENAME, mapOf(0 to "Robin"), emptyList(), listOf("Robin")) { name = true },
            form("maturity limit", PROFILE_LIMITS, emptyMap(), listOf("PG-13"), listOf("PG-13", "null", "false")) { maturity = true },
        )
    }

    private fun kidsPolicy(surface: TestSurface) = Form("the parental restrictions", surface, preferenceTarget("restrictions"), emptyList(),
        mapOf(0 to "9"), "Save restrictions", "Saving…", listOf("9"), After.Stays) { answer ->
        val child = ServerProfile("2", "Child", kids = true, max_age = 10)
        val save: (KidsPolicy) -> Unit = { answer.send("${it.max_age}") }
        if (surface.television) TvKidsPolicyDialog(child, parentKids(), true, false, answer.failure, {}, save, answer.busy, surface.widthDp / 1920f)
        else KidsPolicyDialog(child, parentKids(), true, false, answer.failure, {}, save, answer.busy)
    }

    private fun gatewayGrant(surface: TestSurface) = Form("a gateway grant", surface, gatewayTarget("g1", gatewayGrantTarget(9)), listOf("Access"),
        mapOf(0 to "9"), "Grant", "Granting…", listOf("9"), After.Emptied) { answer ->
        GatewaySettings(GatewaySnapshot(listOf(gateway), secret_storage_configured = true), emptyMap(), mapOf("g1" to emptyList()),
            false, null, null, null, null, {}, {}, { _, _ -> }, {}, { _, account, saved -> answer.send("$account", done = saved) }, { _, _ -> }, {})
    }

    private fun liveOrganizer(surface: TestSurface): List<Form> {
        val content: @Composable (Answer) -> Unit = { answer ->
            LiveOrganizeScreen(LiveOrganizeState(categories = listOf(category), loaded = true, busy = answer.busy), {}, {}, {}, { _, _, _ -> }, { _, _ -> },
                onRenameCategory = { _, _, name, saved -> answer.send("$name", done = saved) }, onPreviewLineup = { _, _, _ -> },
                onApplyLineup = { _, _, _ -> }, onCreateCustomCategory = { name, saved -> answer.send(name, done = saved) },
                onDeleteCustomCategory = {}, onStartHealthCheck = {}, onRefreshHealthCheck = {}, onPollHealthCheck = {}, onRunEpgHeal = {}, onPinEpg = { _, _ -> })
        }
        return listOf(
            Form("a Live category name", surface, liveCategoryRenameTarget("xtream:1", "c1"), listOf("Rename US Sports"), mapOf(1 to "Game night"),
                "Save", "Saving…", listOf("Game night"), After.Gone, content),
            Form("a new Live category", surface, liveCategoryCreateTarget, emptyList(), mapOf(1 to "Weekend sports"),
                "Add", "Adding…", listOf("Weekend sports"), After.Emptied, content),
        )
    }

    private val tvForms = sources(Surfaces.tv) + profileEditor(Surfaces.tv) + profileSettings(Surfaces.tv) + kidsPolicy(Surfaces.tv)
    private val phoneForms = sources(Surfaces.phone) + profileEditor(Surfaces.phone) + profileSettings(Surfaces.phone) + kidsPolicy(Surfaces.phone) +
        gatewayGrant(Surfaces.phone)
    private val desktopForms = sources(Surfaces.desktop1280) + profileEditor(Surfaces.desktop1280) + profileSettings(Surfaces.desktop1280) +
        kidsPolicy(Surfaces.desktop1280) + gatewayGrant(Surfaces.desktop1280) + liveOrganizer(organizer)
    private val onTv = tvForms.map { it.name }
    private val onAPhone = phoneForms.map { it.name }
    private val onDesktop = desktopForms.map { it.name }

    @Test @Each("onTv") fun tvFormsStayOpenUntilTheAnswer(form: String) = check(tvForms, form)

    @Test @Each("onAPhone") fun phoneFormsStayOpenUntilTheAnswer(form: String) = check(phoneForms, form)

    @Test @Each("onDesktop") fun desktopFormsStayOpenUntilTheAnswer(form: String) = check(desktopForms, form)

    @Test fun aRefusedPinChangeOnTvGoesBackToTheCurrentPin() {
        val answer = Answer(profileMutationTarget(PROFILE_PIN))
        val locked = viewer.copy(locked = true)
        FormScene(Surfaces.tv, answer) {
            ProfileEditScreen(locked, 2, false, null, false, {}, { _, _ -> }, { old, next -> answer.send(old, next) }, { _, _, _ -> }, {}, television = true)
        }.use { scene ->
            scene.click("Profile lock")
            scene.type(mapOf(0 to "1111"))
            scene.click("Continue")
            scene.type(mapOf(0 to "4821"))
            scene.click("Save")
            assertEquals(listOf(listOf("1111", "4821")), answer.sent)
            answer.refuse()
            scene.settle()
            assertEquals(1, scene.reasons(), "the reason is in the dialog once: ${scene.labels()}")
            assertNull(scene.hiddenReason(), "the reason is on the screen")
            assertTrue(scene.labels().any { it == "Enter the current PIN" }, "the refused PIN is asked for again: ${scene.labels()}")
            assertTrue(scene.focused()?.config?.contains(SemanticsActions.SetText) == true, "the remote is on the PIN it is about")
            assertEquals(listOf("1111"), scene.values(listOf("1111")))
            scene.type(mapOf(0 to "2222"))
            scene.click("Continue")
            scene.click("Save")
            assertEquals(listOf("2222", "4821"), answer.sent.last(), "the new PIN did not have to be typed again")
        }
    }

    private fun check(forms: List<Form>, name: String) = assertEquals(emptyList(), problems(forms.single { it.name == name }), name)

    private fun problems(form: Form): List<String> {
        val problems = mutableListOf<String>()
        fun expect(holds: Boolean, what: String) { if (!holds) problems += what }
        val answer = Answer(form.target)
        FormScene(form.surface, answer) { form.content(answer) }.use { scene ->
            form.open.forEach(scene::click)
            scene.type(form.typed)
            val typed = form.typed.values.toList()

            fun press(time: String): Int {
                val button = scene.button(form.press) ?: error("no \"${form.press}\" in ${scene.labels()}")
                if (form.surface.television) { button.config[SemanticsActions.RequestFocus].action!!.invoke(); scene.settle() }
                scene.press(checkNotNull(scene.button(form.press)))
                val pressed = scene.node(button.id)
                expect(pressed != null, "the pressed button is gone in the first frame ($time)")
                expect(pressed?.config?.contains(SemanticsProperties.Disabled) == true, "a second press is still possible ($time)")
                form.running?.let { expect(it in pressed?.semanticsLabel().orEmpty(), "\"${pressed?.semanticsLabel()}\" instead of \"$it\" ($time)") }
                if (form.running == null) expect(form.press !in pressed?.semanticsLabel().orEmpty(), "the button does not show that it saves ($time)")
                if (form.surface.television) expect(scene.focused()?.id == button.id, "the remote left the pressed button ($time)")
                expect(scene.values(typed) == typed, "typed values changed to ${scene.values(typed)} ($time)")
                expect(scene.reasons() == 0, "a reason is shown while saving ($time)")
                scene.settle()
                return button.id
            }

            val button = press("first press")
            expect(answer.sent == listOf(form.sends), "sent ${answer.sent}")
            answer.refuse()
            scene.settle()
            expect(scene.reasons() == 1, "the reason is shown ${scene.reasons()} times after a refusal")
            scene.hiddenReason()?.let { expect(false, "the reason is not on the screen after a refusal: $it") }
            expect(scene.values(typed) == typed, "typed values became ${scene.values(typed)} after a refusal")
            expect(scene.button(form.press)?.config?.contains(SemanticsProperties.Disabled) == false, "the form cannot be sent again")
            if (form.surface.television) expect(scene.focused()?.id == button, "the remote is on \"${scene.focused()?.semanticsLabel()}\" after a refusal")
            press("second press")
            expect(answer.sent == listOf(form.sends, form.sends), "sent ${answer.sent} after the second press")
            answer.accept()
            scene.settle()
            when (form.after) {
                After.Gone -> expect(scene.button(form.press) == null, "the form is still open after it was saved")
                After.Emptied -> expect(typed.none { it in scene.values(typed) }, "the saved text is still in its field")
                After.Stays -> Unit
            }
        }
        return problems
    }

    private class FormScene(private val surface: TestSurface, answer: Answer, content: @Composable () -> Unit) : AutoCloseable {
        private var frame = 0L
        private val scene = uiScene(surface.width, surface.height, Density(surface.density, surface.fontScale)) {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(answer.mutations)) {
                surface.Themed { Box(Modifier.fillMaxSize()) { content() } }
            }
        }

        init { settle() }

        private fun owners() = scene.semanticsOwners.toList().reversed().map { owner -> owner.getAllSemanticsNodes(true).filter { it.layoutInfo.isPlaced } }
        private fun fields() = owners().first().filter { it.config.contains(SemanticsActions.SetText) }

        fun settle() = SETTLE_STEPS.forEach { frame += it; scene.renderFrame(frame * FRAME_NANOS) }
        fun labels() = owners().flatten().map { it.semanticsLabel() }
        private fun reasonLines() = owners().first().filter { REASON in it.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") }
        fun reasons() = reasonLines().size
        fun hiddenReason() = reasonLines().firstOrNull()?.let { line ->
            val seen = line.boundsInRoot
            "only $seen of ${line.size}".takeIf { seen.width < line.size.width - 1 || seen.height < line.size.height - 1 || line.size.height == 0 ||
                seen.top < 0 || seen.bottom > surface.height }
        }
        fun node(id: Int) = owners().firstNotNullOfOrNull { nodes -> nodes.firstOrNull { it.id == id } }
        fun focused() = owners().firstNotNullOfOrNull { nodes -> nodes.lastOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true } }
        fun values(typed: List<String>) = owners().first().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }.let { shown ->
            typed.map { value -> if (value in shown || "•".repeat(value.length) in shown) value else "$shown" }
        }

        fun button(label: String): SemanticsNode? = owners().firstNotNullOfOrNull { nodes ->
            val buttons = nodes.filter { it.config.contains(SemanticsActions.OnClick) }
            buttons.lastOrNull { it.semanticsLabel() == label } ?: buttons.lastOrNull { it.semanticsLabel().startsWith("$label ") }
        }

        fun type(values: Map<Int, String>) = values.forEach { (index, value) ->
            fields()[index].config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))
            settle()
        }

        fun press(button: SemanticsNode) {
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            scene.renderFrame(++frame * FRAME_NANOS)
        }

        fun click(label: String) {
            frame = scene.clickWhenReady("'$label' in ${labels()}", from = frame) { button(label) }
            settle()
        }

        override fun close() = scene.close()
    }

    private companion object {
        const val REASON = "The server refused this change."
        val SETTLE_STEPS = listOf(1, 1, 1, 1, 1, 1, 30, 1, 1)
    }
}
