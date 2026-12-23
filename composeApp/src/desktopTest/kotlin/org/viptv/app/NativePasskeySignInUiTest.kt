@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import org.junit.Rule
import org.viptv.app.connection.passkeyNotOnDeviceMessage
import org.viptv.app.connection.passkeyOnlyCode
import org.viptv.app.connection.passkeyOnlyMessage
import org.viptv.app.features.entry.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class NativePasskeySignInUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private inner class SignIn(private val surface: TestSurface, server: String = "https://watch.example", passkeys: Boolean = true, startError: String? = null, startCode: String? = null) {
        var busy by mutableStateOf(false)
        var waiting by mutableStateOf(false)
        var error by mutableStateOf(startError)
        var code by mutableStateOf(startCode)
        val asked = mutableListOf<String>()
        val typed = mutableListOf<String>()
        private var frame = 0L
        val scene: ImageComposeScene = surface.scene(deterministicImages) {
            surface.Themed {
                ConnectScreen(browser = false, origin = server, busy = busy, error = error, local = null,
                    connect = { _, username, password -> typed += "$username/$password"; busy = true },
                    phone = surface.compact, television = surface.television, errorCode = code, startPairing = {},
                    nativePasskey = if (passkeys) NativePasskeySignIn(waiting) { asked += it; busy = true; waiting = true } else null)
            }
        }
        init { frames() }
        fun frames(count: Int = 6) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun answered(message: String? = null, errorCode: String? = null) { busy = false; waiting = false; error = message; code = errorCode; frames() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun named(node: SemanticsNode, value: String) = node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true
        private fun action(value: String) = nodes().lastOrNull { named(it, value) && it.config.contains(SemanticsActions.OnClick) }
        fun has(value: String) = nodes().any { named(it, value) }
        fun enabled(value: String) = action(value)?.let { !it.config.contains(SemanticsProperties.Disabled) } == true
        fun focused(value: String) = action(value)?.config?.getOrNull(SemanticsProperties.Focused) == true
        fun click(value: String) {
            frame = scene.clickWhenReady(what = "a clickable '$value'", from = frame) { action(value) }
            frames()
        }
        fun fields() = nodes().filter { it.config.contains(SemanticsActions.SetText) }
        fun value(index: Int) = fields()[index].config[SemanticsProperties.EditableText].text
        fun type(index: Int, value: String) { fields()[index].config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)); frames() }
        fun await(what: String, condition: () -> Boolean) { frame = scene.renderUntil(timeout = 10.seconds, from = frame, what = what, condition = condition) }
    }

    private fun onTouch(check: (TestSurface) -> Unit) = listOf(Surfaces.phone, Surfaces.tablet).forEach(check)
    private fun SignIn.use(check: SignIn.() -> Unit) = try { check() } finally { scene.close() }

    @Test fun theFirstPageStartsThePasskeyAndWaitsInPlace() = onTouch { surface ->
        SignIn(surface).use {
            click(passkeySignInLabel)
            assertEquals(listOf("https://watch.example"), asked, surface.name)
            assertTrue(has(passkeyWaitingLabel) && !has(passkeySignInLabel), surface.name)
            assertFalse(enabled(passkeyWaitingLabel), "${surface.name}: a second press asks nothing")
            answered()
            assertTrue(enabled(passkeySignInLabel) && enabled("Use a password"), "${surface.name}: a closed sheet leaves the page as it was")
            click(passkeySignInLabel)
            answered(passkeyNotOnDeviceMessage)
            assertTrue(has(passkeyNotOnDeviceMessage) && enabled(passkeySignInLabel), surface.name)
        }
    }

    @Test fun withoutAServerThePasskeyAsksForTheAddressFirst() = onTouch { surface ->
        SignIn(surface, server = "").use {
            click(passkeySignInLabel)
            assertTrue(asked.isEmpty() && has("Server address"), surface.name)
            type(fields().lastIndex, "https://watch.example")
            click("Continue")
            assertEquals(listOf("https://watch.example"), asked, surface.name)
            assertFalse(has("Server address"))
        }
    }

    @Test fun thePasswordPanelOffersThePasskeyUnderSignIn() = onTouch { surface ->
        SignIn(surface).use {
            click("Use a password")
            type(0, "made-up"); type(1, "a made-up password")
            click(passkeySignInLabel)
            assertEquals(1, asked.size, surface.name)
            assertTrue(has(passkeyWaitingLabel) && has("Sign in") && !has("Signing in…"), surface.name)
            answered()
            assertEquals("a made-up password".length, value(1).length, "${surface.name}: a closed sheet keeps what was typed")
            assertTrue(typed.isEmpty())
        }
    }

    @Test fun theTypedPasswordStaysUntilTheServerAnswers() = onTouch { surface ->
        SignIn(surface).use {
            click("Use a password")
            type(0, "made-up"); type(1, "a made-up password")
            click("Sign in")
            assertEquals(listOf("made-up/a made-up password"), typed, surface.name)
            assertTrue(has("Signing in…"))
            assertFalse(value(1).isEmpty(), "${surface.name}: the system saves the password from this field")
            answered("That password is not correct.")
            assertEquals("", value(1), surface.name)
        }
    }

    @Test fun aPasskeyOnlyAccountIsSentToThePasskeyButton() = onTouch { surface ->
        SignIn(surface).use {
            click("Use a password")
            type(0, "made-up"); type(1, "a made-up password")
            click("Sign in")
            answered(passkeyOnlyMessage, passkeyOnlyCode)
            await("the passkey button to take focus") { focused(passkeySignInLabel) }
            assertTrue(has(passkeyOnlyMessage), surface.name)
            assertFalse(has(passkeyOnlyAppMessage) || has(allSignInOptionsLabel) && surface.compact, surface.name)
        }
    }

    @Test fun noPasskeyActionWithoutAPasswordManagerOrOnTv() {
        for ((surface, passkeys) in listOf(Surfaces.phone to false, Surfaces.tablet to false, Surfaces.tv to true)) SignIn(surface, passkeys = passkeys).use {
            assertFalse(has(passkeySignInLabel), surface.name)
            if (!surface.television) {
                click("Use a password")
                assertFalse(has(passkeySignInLabel) || has("or"), surface.name)
            }
        }
    }
}
