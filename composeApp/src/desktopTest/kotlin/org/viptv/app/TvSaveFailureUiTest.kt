@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.Rule
import org.viptv.app.TvPageScene.Companion.box
import org.viptv.app.TvPageScene.Companion.isText
import org.viptv.app.TvPageScene.Companion.label
import org.viptv.app.connection.Profile
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.settings.TvSettingsScreen
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.features.settings.TvSourceIntegrationPage
import org.viptv.app.features.settings.TvXtreamPage
import org.viptv.app.guardrails.TestTimeout

@TestTimeout(300)
class TvSaveFailureUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private var failure by mutableStateOf<String?>(null)
    private val source = SourceIntegrationSchema("fixture", "Fixture source", "Needs configuration", runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("server", "Server")), provider_choices = List(24) { SourceProviderChoice("p$it", "Provider $it") })
    private val connection = XtreamConnection(1, "Fixture lineup", XtreamScopes(true, true, true, true), true, XtreamRefresh("succeeded", null))

    private val sourceForm = TvPage("source form") { surface ->
        surface.Themed { TvSourceIntegrationPage(source, false, failure, {}, {}, surface.widthDp / 1920f, "Sam") }
    }

    private fun connectionPage(name: String, vararg open: String) = TvPage(name, open.toList()) { surface ->
        surface.Themed {
            TvSettingsScreen(false, emptyList(), emptySet(), false, null, null, {}, { _, _ -> }, {}, {}, Profile("2", "Sam", null),
                initialSection = TvSettingsSection.Sources, sourceIntegrations = { _, _, scale ->
                    TvXtreamPage(connection, creating = false, defaultLive = false, busy = false, error = failure, canManage = true, manageNote = "",
                        scale = scale, close = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                        sync = {}, setDefault = {}, remove = {})
                })
        }
    }

    @Test fun theReasonIsOnScreenWithTheButtonThatWasPressed() {
        val pages = listOf(sourceForm to "Save", connectionPage("connection form", "Edit name and content") to "Save",
            connectionPage("connection actions") to "Sync now", connectionPage("connection actions") to "Remove connection")
        val problems = pages.flatMap { (page, button) ->
            TvTextAndRingRoomTest.TEXT_SIZES.flatMap { surface ->
                failure = null
                TvPageScene(deterministicImages, surface, page).use { scene ->
                    assertTrue(scene.focus(scene.control(button)), "'$button' takes focus on the ${page.name}")
                    failure = "The server refused this login. Check the address and try again."
                    scene.settle()
                    val reason = scene.nodes().singleOrNull { it.isText() && it.label().startsWith("Nothing was saved.") }
                    val pressed = scene.control(button)
                    listOfNotNull(
                        "the reason is cut off or missing".takeUnless { reason != null && reason.isWhole(surface) },
                        "'$button' is cut off".takeUnless { pressed.isWhole(surface) },
                        "'$button' lost focus".takeUnless { pressed.config.getOrNull(SemanticsProperties.Focused) == true },
                    ).map { "${page.name} at text size ${surface.tvTextScale}, focus on '$button': $it" }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private fun SemanticsNode.isWhole(surface: TestSurface): Boolean {
        val box = box()
        return boundsInRoot == box && box.top >= 0f && box.left >= 0f && box.right <= surface.width && box.bottom <= surface.height
    }
}
