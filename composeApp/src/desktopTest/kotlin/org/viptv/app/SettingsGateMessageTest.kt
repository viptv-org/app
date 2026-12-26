package org.viptv.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.connection.*
import org.viptv.app.features.settings.*
import org.viptv.app.state.VodMatchRow
import org.viptv.app.state.VodMatchesState
import org.viptv.app.state.householdPinOwnerOnly
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class SettingsGateMessageTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private var frameTime = 0L

    private val failure = "This request could not be completed. Try again."
    private val connections = listOf(XtreamConnection(1, "Living room", XtreamScopes(), true, XtreamRefresh("succeeded", null)))
    private val management = ProfileManagement(
        listOf(ServerProfile("1", "Viewer")),
        ProfileCapabilities(FeatureAvailability("Available"), FeatureAvailability("Available"), FeatureAvailability("Available"),
            FeatureAvailability("Available"), FeatureAvailability("Unsupported"), FeatureAvailability("Available")),
        ParentAccess(pin_configured = true, unlocked = true, restricted = false))

    private fun matches(error: String?) = VodMatchesState(error = error, loaded = true,
        rows = if (error == null) listOf(VodMatchRow("vod:1", 1, "movie", "The Glass Harbour", 2016)) else emptyList())

    private class Gated(val name: String, val note: String, val width: Int, val height: Int,
        val content: @Composable (canManage: Boolean, error: String?) -> Unit)

    private val screens = listOf(
        Gated("phone Xtream", xtreamReadOnly, 390, 1200) { canManage, error ->
            XtreamConnectionsSettings(connections.takeIf { error == null }, null, false, error, null, canManage, xtreamReadOnly,
                compact = true, back = {}, request = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> },
                replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        },
        Gated("TV Xtream", xtreamReadOnly, 1920, 1080) { canManage, error ->
            TvXtreamConnections(connections.takeIf { error == null }, null, false, error, null, canManage, xtreamReadOnly, 1f,
                FocusRequester(), FocusRequester(), request = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> },
                replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        },
        Gated("Add-ons", addonManagementUnavailable, 390, 1200) { canManage, error ->
            AddonSettingsFixture(false, emptyList(), emptySet(), false, error, null, {}, { _, _ -> }, {}, back = {},
                managementAvailable = canManage)
        },
        Gated("Household PIN", householdPinOwnerOnly, 390, 1200) { canManage, error ->
            HouseholdPinSettings(management, false, error, null, 0L, {}, {}, { _, _ -> }, compact = true, canManage = canManage)
        },
        Gated("phone VOD matches", vodMatchesReadOnly, 390, 1200) { canManage, error ->
            VodMatchesSettings(matches(error), {}, {}, {}, {}, {}, {}, {}, {}, {}, compact = true, canManage = canManage)
        },
        Gated("TV VOD matches", vodMatchesReadOnly, 1920, 1080) { canManage, error ->
            TvVodMatchesSettings(matches(error), 1f, FocusRequester(), FocusRequester(), {}, {}, {}, {}, {}, {}, {}, {}, {}, canManage = canManage)
        },
    )

    @Test fun everyGatedScreenShowsExactlyOneMessage() {
        for (screen in screens) {
            for ((canManage, error) in listOf(false to failure, true to failure, false to null, true to null)) {
                val shown = texts(screen) { screen.content(canManage, error) }
                val label = "${screen.name} canManage=$canManage error=$error: $shown"
                val messages = shown.count { it == failure || it == screen.note }
                when {
                    error != null -> { assertEquals(1, shown.count { it == failure }, label); assertFalse(screen.note in shown, label) }
                    !canManage -> assertEquals(1, shown.count { it == screen.note }, label)
                    else -> assertEquals(0, messages, label)
                }
                assertFalse(shown.any { it.contains("signed-in phone") }, label)
                assertFalse(shown.any { it == "Could not load connections." }, label)
            }
        }
    }

    private fun texts(screen: Gated, content: @Composable () -> Unit): List<String> {
        val scene = ImageComposeScene(screen.width, screen.height, Density(1f)) { ViptvTheme { content() } }
        try {
            repeat(24) { frameTime += 16_666_667L; scene.render(frameTime).close() }
            return scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
                .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        } finally { scene.close() }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
}
