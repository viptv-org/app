package org.viptv.app

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.viptv.app.components.CredentialFields
import org.viptv.app.components.CredentialFormContent
import org.viptv.app.components.DomTextHost
import org.viptv.app.components.DomTextSpec
import org.viptv.app.components.LocalDomTextHost
import org.viptv.app.components.credentialProgressTag
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class CredentialFormContentTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val longError = "That username and password didn't match an account on this server. Check both, or recover your account with the code you saved."

    private class RecordingHost : DomTextHost {
        val specs = linkedMapOf<String, DomTextSpec>()
        @Composable override fun Field(spec: DomTextSpec, modifier: Modifier,
            decoration: @Composable (input: @Composable (Modifier) -> Unit) -> Unit) {
            specs[spec.label] = spec
            Box(modifier.focusable()) { decoration { inputModifier -> Box(inputModifier) } }
        }
    }

    private fun scene(host: DomTextHost?, width: Int, busy: Boolean = false, showProgress: Boolean = true,
        error: String? = null, onSubmit: () -> Unit = {}) = ImageComposeScene(width, 900, Density(1f)) {
        val form: @Composable () -> Unit = {
            ViptvTheme { Box(Modifier.width(width.dp)) {
                CredentialFormContent(CredentialFields.signIn("fixture-user", "fixture-password"), "Sign in", valid = true,
                    busy = busy, error = error, onChange = { _, _ -> }, onSubmit = onSubmit, showProgress = showProgress)
            } }
        }
        if (host == null) form() else CompositionLocalProvider(LocalDomTextHost provides host) { form() }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
    private fun ImageComposeScene.text(value: String) =
        nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true }
    private fun ImageComposeScene.progress() =
        nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == credentialProgressTag }

    @Test fun browserFieldsCarryPasswordManagerSemanticsToTheDomInput() {
        val host = RecordingHost()
        var submits = 0
        val scene = scene(host, 390, onSubmit = { submits++ })
        try {
            scene.renderUntil(what = "both credential inputs") { host.specs.size == 2 }
            val username = host.specs.getValue("Username")
            val password = host.specs.getValue("Password")
            assertEquals(listOf("username", "password"), listOf(username.name, password.name))
            assertEquals(listOf("username", "current-password"), listOf(username.autocomplete, password.autocomplete))
            assertEquals(listOf(false, true), listOf(username.secret, password.secret))
            assertEquals(listOf("next", "go"), listOf(username.enterKeyHint, password.enterKeyHint))
            password.onEnter!!.invoke()
            assertEquals(1, submits, "Enter in the last field submits the form")
        } finally { scene.close() }
    }

    @Test fun longErrorsWrapWithoutClippingOnEveryWidth() {
        for (host in listOf(RecordingHost(), null)) for (width in listOf(320, 390, 640)) {
            val scene = scene(host, width, error = longError)
            try {
                scene.renderUntil(what = "error text at $width") { scene.text(longError) != null }
                scene.render()
                val bounds = scene.text(longError)!!.boundsInRoot
                assertTrue(bounds.height >= 36f, "A long error wraps onto several lines at $width, got $bounds")
                assertTrue(bounds.right <= width + 0.5f && bounds.left >= 0f, "Error stays inside the form at $width, got $bounds")
                val button = scene.text("Sign in")!!.boundsInRoot
                assertTrue(button.top >= bounds.bottom, "The submit row sits below the whole error at $width")
            } finally { scene.close() }
        }
    }

    @Test fun progressShowsOnlyWhileBusyAndRequested() {
        for (host in listOf(RecordingHost(), null)) {
            for ((busy, showProgress, expected) in listOf(Triple(true, true, true), Triple(true, false, false), Triple(false, true, false))) {
                val scene = scene(host, 390, busy = busy, showProgress = showProgress)
                try {
                    scene.renderUntil(what = "sign-in button") { scene.text("Sign in") != null }
                    assertEquals(expected, scene.progress(), "busy=$busy showProgress=$showProgress web=${host != null}")
                } finally { scene.close() }
            }
        }
    }
}
