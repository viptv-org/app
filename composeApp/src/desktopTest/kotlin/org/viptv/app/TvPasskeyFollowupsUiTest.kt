@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.*
import org.junit.Rule
import org.viptv.app.connection.AccountSecurity
import org.viptv.app.connection.passkeyOnlyCode
import org.viptv.app.connection.passkeyOnlyMessage
import org.viptv.app.features.entry.ConnectScreen
import org.viptv.app.features.entry.passkeyOnlyTvMessage
import org.viptv.app.features.entry.useYourPhoneLabel
import org.viptv.app.features.settings.TvAccountInfo
import org.viptv.app.features.settings.TvSettingsScreen
import org.viptv.app.features.settings.TvSettingsSection
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

class TvPasskeyFollowupsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun tvAccountSecurityShowsPasswordOffReadOnlyWhenPasskeyOnlyIsOn() {
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                TvSettingsScreen(
                    local = false,
                    addons = emptyList(),
                    enabled = emptySet(),
                    busy = false,
                    error = null,
                    notice = null,
                    install = {},
                    toggle = { _, _ -> },
                    profiles = {},
                    leave = {},
                    profile = null,
                    initialSection = TvSettingsSection.Account,
                    account = TvAccountInfo(
                        name = "Viewer Name",
                        username = "viewer",
                        role = "owner",
                        security = AccountSecurity(passwordLogin = false, totpEnabled = false, passkeys = 1, recoveryCodeSet = true),
                    ),
                )
            }
        }
        val ui = Ui(scene)
        try {
            ui.frames()
            assertTrue(ui.has("Password Off"), "TV Account & security should read Password Off: ${ui.texts()}")
            assertFalse(ui.clickable("Password"), "TV Password row must stay read-only")
            assertFalse(ui.has("Change password"), "TV has no Change password flow")
        } finally {
            scene.close()
        }
    }

    @Test fun tvPasskeyOnlyRefusalShowsUseYourPhoneAndSwitchesToTvPairingFlow() {
        val origin = "https://watch.example"
        val started = mutableListOf<String>()
        val scene = Surfaces.tv.scene(deterministicImages) {
            Surfaces.tv.Themed {
                ConnectScreen(
                    browser = false,
                    origin = origin,
                    busy = false,
                    error = passkeyOnlyMessage,
                    local = null,
                    connect = { _, _, _ -> },
                    television = true,
                    startPairing = { started += it },
                    errorCode = passkeyOnlyCode,
                )
            }
        }
        val ui = Ui(scene)
        try {
            ui.frames()
            ui.click("Sign in")
            ui.await("TV sign-in choices") { ui.clickable("Use a password") }
            ui.click("Use a password")
            ui.await("TV passkey-only refusal and button") {
                ui.has(passkeyOnlyTvMessage) && ui.clickable(useYourPhoneLabel)
            }
            val usePhone = assertNotNull(ui.action(useYourPhoneLabel))
            assertEquals(true, usePhone.config.getOrNull(SemanticsProperties.Focused), "Use your phone should take TV focus")

            ui.click(useYourPhoneLabel)
            ui.await("TV phone pairing flow") { ui.has("Scan with your phone") && started.isNotEmpty() }
            assertEquals(listOf(origin), started)
            assertFalse(ui.has(passkeyOnlyTvMessage), "TV pairing screen must not display the password refusal error")
        } finally {
            scene.close()
        }
    }

    private class Ui(val scene: ImageComposeScene) {
        private var frame = 0L
        fun frames(count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
        private fun nodes() = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
        private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
        fun texts() = nodes().map(::text).filter { it.isNotEmpty() }
        fun has(value: String) = nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == value } } ||
            value in texts()
        fun action(label: String) = nodes().lastOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                (text(node) == label || node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true)
        }
        fun clickable(label: String) = action(label) != null
        fun click(label: String) {
            val node = assertNotNull(action(label), "No clickable \"$label\": ${texts()}")
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
            frames()
        }
        fun await(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(timeout = 10.seconds, from = frame, what = what, condition = condition)
            frames()
        }
    }
}
