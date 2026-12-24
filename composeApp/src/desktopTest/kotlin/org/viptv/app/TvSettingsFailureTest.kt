package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.ParentTitlesState
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.RemoteConnection
import org.viptv.app.connection.RemoteSessionStore
import org.viptv.app.connection.SavedRemoteSession
import org.viptv.app.connection.configureTransport
import org.viptv.app.features.settings.SettingsRoute
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.VodMatchesState
import org.viptv.app.theme.ViptvTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val ACTION = "The last action failed."
private const val PREFERENCES = "The preferences could not be saved."
private const val SOURCES = "The source integrations could not be loaded."
private const val GATEWAYS = "The gateways could not be loaded."
private const val VOD = "The VOD matches could not be loaded."
private val failures = listOf(ACTION, PREFERENCES, SOURCES, GATEWAYS, VOD)

private object NoFailureSession : RemoteSessionStore {
    override suspend fun read(): SavedRemoteSession? = null
    override suspend fun save(session: SavedRemoteSession) = Unit
    override suspend fun clear() = Unit
}

@TestTimeout(180)
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvSettingsFailureTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun failed(section: TvSettingsSection) = ApplicationState(screen = Screen.Settings, settingsEntrySection = section.label,
        selectedProfile = "1", profiles = parentFixture().cards(), profileManagement = parentFixture(), parentSettings = parentFixture(),
        accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), preferences = PreferencesSnapshot(),
        vodMatches = VodMatchesState(loaded = true, error = VOD),
        error = ACTION, preferencesError = PREFERENCES, sourceIntegrationError = SOURCES, gatewaysError = GATEWAYS)

    private fun shown(state: ApplicationState, open: String? = null): List<String> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val remote = RemoteConnection("https://watch.example", NoFailureSession,
            HttpClient(MockEngine { respond("{}", HttpStatusCode.InternalServerError) }) { configureTransport() }, browserMode = false)
        val controller = ApplicationController(scope, NoFailureSession).also { it.connection = remote }
        val scene = uiScene(960, 540, Density(1f)) {
            ViptvTheme(true) { SettingsRoute(state, controller, browser = false, television = true) }
        }
        try {
            var frame = 0L
            repeat(20) { scene.renderFrame(frame++ * 16_666_667L) }
            if (open != null) {
                frame = scene.clickWhenReady("a clickable '$open'", from = frame) {
                    scene.nodes(merged = true).firstOrNull { it.semanticsLabel().startsWith(open) && it.config.contains(SemanticsActions.OnClick) }
                }
                repeat(20) { scene.renderFrame(frame++ * 16_666_667L) }
            }
            return scene.nodes(merged = false).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
        } finally { scene.close(); scope.cancel(); remote.close() }
    }

    private fun ImageComposeScene.nodes(merged: Boolean) = semanticsOwners.flatMap { it.getAllSemanticsNodes(merged) }

    private fun assertShownOnce(page: String, texts: List<String>, own: String?) {
        for (failure in failures) assertTrue(texts.count { it == failure } <= 1, "$page repeats '$failure': $texts")
        if (own != null) assertEquals(1, texts.count { it == own }, "$page hides its own failure: $texts")
    }

    @Test fun everySectionShowsItsFailureOnce() {
        for (section in TvSettingsSection.entries.filterNot { it.leavesSettings }) {
            val own = when (section) {
                TvSettingsSection.Addons -> null
                TvSettingsSection.Sources -> SOURCES
                TvSettingsSection.Gateways -> GATEWAYS
                TvSettingsSection.VodMatches -> VOD
                else -> ACTION
            }
            assertShownOnce(section.label, shown(failed(section)), own)
        }
    }

    @Test fun thePagesInsideASectionShowTheirFailureOnce() {
        assertShownOnce("Devices & sessions", shown(failed(TvSettingsSection.Account), open = "Devices & sessions"), ACTION)
        for (section in listOf(TvSettingsSection.Profile, TvSettingsSection.Parental))
            assertShownOnce("The approved titles in ${section.label}",
                shown(failed(section).copy(parentTitles = ParentTitlesState("2", "Child", loaded = true))), ACTION)
    }

    @Test fun aSectionWithoutItsPreferencesShowsTheReasonOnce() {
        for (section in listOf(TvSettingsSection.Playback, TvSettingsSection.Subtitles))
            assertShownOnce("${section.label} without preferences", shown(failed(section).copy(preferences = null)), PREFERENCES)
    }

    @Test fun anAccountThatDidNotLoadShowsTheReasonOnce() =
        assertShownOnce("Account without its data", shown(failed(TvSettingsSection.Account).copy(accountIdentity = null)), ACTION)
}
