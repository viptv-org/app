package org.viptv.app.components

import android.os.Looper
import android.view.autofill.AutofillManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.FillableData
import androidx.compose.ui.autofill.createFromText
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAutofillManager
import org.robolectric.shadows.ShadowChoreographer
import org.viptv.app.RecordedList
import org.viptv.app.connection.AutofilledPassword
import org.viptv.app.features.entry.AccountForm
import org.viptv.app.features.entry.DesktopPasswordPanel
import org.viptv.app.features.entry.MobilePasswordPanel
import org.viptv.app.theme.ViptvTheme
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val FRAME = Duration.ofMillis(16)

@Implements(AutofillManager::class)
class RecordingAutofillManager : ShadowAutofillManager() {
    @Implementation fun commit() = end("commit")
    @Implementation fun cancel() = end("cancel")
    companion object {
        val ended = RecordedList<String>()
        private var session = true
        private fun end(how: String) { if (session) { ended += how; session = false } }
        fun start() { ended.clear(); session = true }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36], shadows = [RecordingAutofillManager::class])
class FieldAutofillTest {
    @Before fun reset() { RecordingAutofillManager.start() }

    private class Page(private val clock: BroadcastFrameClock, private val root: () -> RootForTest) {
        private var now = 0L
        fun frames(count: Int = 12) = repeat(count) {
            Snapshot.sendApplyNotifications()
            now += FRAME.toNanos()
            clock.sendFrame(now)
            shadowOf(Looper.getMainLooper()).idleFor(FRAME)
        }
        val fields: List<SemanticsNode> get() = root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .filter { it.config.getOrNull(SemanticsActions.SetText) != null }
        val types: List<ContentType?> get() = fields.map { it.config.getOrNull(SemanticsProperties.ContentType) }
        fun offered(index: Int) = fields[index].config.getOrNull(SemanticsProperties.ContentDataType) == ContentDataType.Text
        fun text(index: Int) = fields[index].config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        fun fill(index: Int, value: String): Boolean {
            val fill = assertNotNull(fields[index].config.getOrNull(SemanticsActions.OnFillData)?.action)
            return fill(assertNotNull(FillableData.createFromText(value))).also { frames() }
        }
        fun assertRefusesFill(index: Int) {
            val before = text(index)
            assertFalse(offered(index), "field $index must not be offered to the autofill service")
            assertFalse(fill(index, "s3cret-value"), "field $index must refuse a fill")
            assertEquals(before, text(index))
            assertTrue(types[index] !in listOf(ContentType.Username, ContentType.Password, ContentType.NewPassword, ContentType.SmsOtpCode))
        }
    }

    // Compose's own main dispatcher outlives a test and never runs again once Robolectric resets the looper.
    private fun page(content: @Composable () -> Unit, check: Page.() -> Unit) {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(FRAME)
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Unconfined + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
                val activity = controller.setup().get()
                var root: RootForTest? = null
                activity.setContentView(ComposeView(activity).apply {
                    setParentCompositionContext(recomposer)
                    setContent {
                        root = LocalView.current as RootForTest
                        ViptvTheme { content() }
                    }
                })
                Page(clock) { assertNotNull(root) }.apply { frames(); check() }
            }
        } finally { recomposer.cancel(); scope.cancel() }
    }

    private val panels: List<@Composable (connect: (String, String, String) -> Unit) -> Unit> = listOf(
        { connect -> Column { MobilePasswordPanel("https://watch.example", false, null, connect) } },
        { connect -> DesktopPasswordPanel("https://watch.example", false, null, {}, connect) },
    )

    @Test fun signInFieldsAreTypedAndAFillNeverSubmits() {
        for (panel in panels) {
            val sent = RecordedList<String>()
            page({ panel { _, username, _ -> sent += username } }) {
                assertEquals(listOf<ContentType?>(ContentType.Username, ContentType.Password), types)
                assertTrue(offered(0) && offered(1))
                assertTrue(fill(0, "made-up"))
                assertTrue(fill(1, "a made-up password"))
                assertEquals("made-up", text(0))
                assertTrue(AutofilledPassword.take("a made-up password"))
                assertTrue(sent.isEmpty(), "a fill must wait for Sign in")
            }
        }
    }

    @Test fun theServerAddressIsNotAnAccountField() = page({
        Column { MobilePasswordPanel("", false, null, { _, _, _ -> }) }
    }) {
        assertEquals(3, fields.size)
        assertRefusesFill(2)
    }

    @Test fun aNewAccountTakesAUsernameAndANewPassword() = page({
        Column { AccountForm(false, false, null, { _, _, _ -> }) }
    }) {
        assertEquals(4, fields.size)
        assertEquals(ContentType.Username, types[0])
        assertRefusesFill(1)
        assertEquals(listOf<ContentType?>(ContentType.NewPassword, ContentType.NewPassword), types.drop(2))
    }

    @Test fun aRecoveryCodeIsNeverFilled() = page({
        Column { AccountForm(true, false, null, { _, _, _ -> }) }
    }) {
        assertEquals(ContentType.Username, types[0])
        assertRefusesFill(1)
        assertEquals(listOf<ContentType?>(ContentType.NewPassword, ContentType.NewPassword), types.drop(2))
    }

    @Test fun pinsPairingCodesAndOtherServicesPasswordsAreNeverFilled() = page({
        Column {
            AppTextField("", {}, autocomplete = "one-time-code", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
            AppBasicTextField("", {}, label = "PIN", autocomplete = "one-time-code", keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            AppTextField("", {}, autocomplete = "current-password", autofill = FieldAutofill.Off,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            AppTextField("", {}, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
        }
    }) {
        assertEquals(4, fields.size)
        fields.indices.forEach(::assertRefusesFill)
    }

    @Test fun aFilledCodeWaitsForVerify() {
        val input = AuthCodeInput()
        val sent = RecordedList<String>()
        page({ AuthCodeField(input, busy = false, submit = { sent += it }, height = 48.dp, fontSize = 18.sp) }) {
            assertEquals(listOf<ContentType?>(ContentType.SmsOtpCode), types)
            assertTrue(fill(0, "123 456"))
            assertEquals("123456", input.value)
            assertTrue(sent.isEmpty())
            input.submit(busy = false) { sent += it }
            assertEquals(listOf("123456"), sent)
        }
    }

    @Test fun aFilledConfirmationCodeUsesItsOwnPath() {
        var typed = ""
        var filled = ""
        page({ AuthenticationCodeField("", { typed = it }, fill = { filled = it }) }) {
            assertTrue(fill(0, "654321"))
            assertEquals("654321", filled)
            assertEquals("", typed)
        }
    }

    @Test @Config(qualifiers = "television") fun aTelevisionOffersNothing() = page({
        Column {
            TvTextField("", {}, 1f, label = "Password", secret = true)
            AccountForm(false, false, null, { _, _, _ -> })
        }
    }) {
        assertEquals(5, fields.size)
        fields.indices.forEach(::assertRefusesFill)
    }

    @Test fun leavingTheFormAfterARefusalDropsWhatWasTyped() {
        var open by mutableStateOf(true)
        page({ if (open) Column { MobilePasswordPanel("https://watch.example", false, "That password is not correct.", { _, _, _ -> }) } }) {
            fill(0, "made-up")
            assertEquals(emptyList(), RecordingAutofillManager.ended)
            open = false
            frames()
            assertEquals(listOf("cancel"), RecordingAutofillManager.ended)
        }
    }

    @Test fun composeWouldOfferToSaveAFieldThatDoesNotDropIt() {
        var open by mutableStateOf(true)
        page({ if (open) BasicTextField("", {}, Modifier.semantics { contentType = ContentType.Password }) }) {
            open = false
            frames()
            assertEquals(listOf("commit"), RecordingAutofillManager.ended)
        }
    }

    @Test fun anUnmarkedFieldStaysWithoutAType() = page({ AppTextField("", {}) }) { assertNull(types.single()) }
}
