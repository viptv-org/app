package org.viptv.app

import androidx.compose.runtime.Composable
import org.viptv.app.connection.RecoveryKit
import org.viptv.app.features.entry.ProfileEditScreen
import org.viptv.app.features.entry.RecoveryCodesScreen
import org.viptv.app.features.library.LibraryScreen
import org.viptv.app.features.library.MyListSegment
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.preview.PreviewData
import org.viptv.app.preview.UiPreview
import org.viptv.app.state.Screen
import org.viptv.engine.wire.Capability
import org.viptv.engine.wire.IntegrationConnection

internal class CatalogPage(
    val name: String,
    val screen: Screen,
    val formFactors: Set<FormFactor>,
    val content: @Composable (TestSurface) -> Unit,
) {
    fun on(surface: TestSurface) = surface.formFactor in formFactors
    override fun toString() = name
}

internal object PageCatalog {
    private val everywhere = FormFactor.entries.toSet()
    private val tvOnly = setOf(FormFactor.Television)
    private val notTv = setOf(FormFactor.Touch, FormFactor.Pointer)

    val unrendered: Map<Pair<Screen, FormFactor>, String> = buildMap {
        FormFactor.entries.forEach { put(Screen.Downloads to it, "needs a download store; DownloadsUiTest renders it") }
        put(Screen.ContinueWatching to FormFactor.Television, "TV has no Continue Watching page")
    }

    private fun preview(name: String, screen: Screen, variant: String, on: Set<FormFactor> = everywhere,
        offline: Boolean = false, saveFailed: Boolean = false) =
        CatalogPage(name, screen, on) { surface ->
            UiPreview(television = surface.television, browser = surface.browser, desktop = surface.desktop,
                handheld = surface.formFactor == FormFactor.Touch && surface.compact, screen = screen, tvDetailVariant = variant,
                offline = offline, saveFailed = saveFailed)
        }

    private val installedAddons = listOf(
        IntegrationConnection("addon:1", "stremio", "7", null, "Quiet Orbit", true, 1, listOf(Capability.SOURCES, Capability.METADATA)),
        IntegrationConnection("addon:2", "stremio", "7", null, "The Glass Harbour Archive: Remastered Collection", true, 2, listOf(Capability.SOURCES)),
        IntegrationConnection("addon:3", "stremio", "7", null, "Paper Lantern Live", true, 3, listOf(Capability.LIVETV, Capability.SUBTITLES)),
    )

    val pages: List<CatalogPage> = listOf(
        preview("signin", Screen.Connect, "Welcome"),
        preview("signin-choice", Screen.Connect, "Choice", tvOnly),
        preview("create-account-choice", Screen.Connect, "CreateChoice", tvOnly),
        preview("create-account-phone", Screen.Connect, "CreatePhone", tvOnly),
        preview("create-account-remote", Screen.Connect, "CreateRemote", tvOnly),
        preview("pairing", Screen.Connect, "Pairing", tvOnly),
        preview("splash", Screen.Connect, "Splash", tvOnly),
        CatalogPage("recovery-codes", Screen.RecoveryCodes, everywhere) { surface ->
            surface.Themed {
                RecoveryCodesScreen(RecoveryKit(listOf("K7QX-2M9D-WF4R-8HTN"), recovered = false), busy = false, error = null,
                    proceed = {}, signIn = {}, television = surface.television)
            }
        },
        preview("profiles", Screen.Profiles, "Profiles"),
        preview("profiles-locked", Screen.Profiles, "Locked", tvOnly),
        preview("pin", Screen.ProfilePin, "Pin"),
        preview("profile-edit", Screen.ProfileEdit, "ProfileEdit", tvOnly),
        CatalogPage("profile-edit", Screen.ProfileEdit, notTv) { surface ->
            surface.Themed {
                ProfileEditScreen(PreviewData.profile, PreviewData.profiles.size, busy = false, error = null, compact = surface.compact,
                    back = {}, rename = { _, _ -> }, setPin = { _, _ -> }, setAvatar = { _, _, _ -> }, delete = {})
            }
        },
        preview("home", Screen.Home, "Home"),
        preview("home-offline", Screen.Home, "Home", offline = true),
        preview("home-failure-line", Screen.Home, "Home", saveFailed = true),
        preview("home-offline-failure", Screen.Home, "Home", offline = true, saveFailed = true),
        preview("home-loading", Screen.Home, "Loading", tvOnly),
        preview("discover", Screen.Discover, "Movies"),
        preview("browse-movies", Screen.Movies, "Movies"),
        preview("browse-series", Screen.Series, "Series"),
        preview("browse-anime", Screen.Anime, "Series"),
        preview("browse-empty", Screen.Movies, "Empty", tvOnly),
        preview("calendar", Screen.Calendar, "Calendar"),
        preview("search", Screen.Search, "Search"),
        preview("title-movie", Screen.Details, "Movie"),
        preview("title-series", Screen.Details, "Series"),
        preview("title-seasons", Screen.Details, "SeriesSeasons"),
        preview("sources", Screen.Sources, "Sources"),
        preview("sources-loading", Screen.Sources, "Loading", tvOnly),
        preview("sources-empty", Screen.Sources, "Empty", tvOnly),
        preview("player", Screen.Player, "Playing"),
        preview("player-tracks", Screen.Player, "Tracks", tvOnly),
        preview("player-skip", Screen.Player, "Skip", tvOnly),
        preview("player-scrub", Screen.Player, "Scrub", tvOnly),
        preview("player-error", Screen.Player, "Error"),
        preview("live", Screen.Live, "Live"),
        preview("library", Screen.Library, "Library"),
        preview("library-empty", Screen.Library, "Empty", tvOnly),
        preview("library-long", Screen.Library, "Long", notTv),
        CatalogPage("continue-watching", Screen.ContinueWatching, notTv) { surface ->
            surface.Themed {
                LibraryScreen(PreviewData.posters, true, false, {}, {}, {}, segment = MyListSegment.Continue)
            }
        },
        preview("history", Screen.History, "History"),
        preview("settings", Screen.Settings, "Settings", notTv),
        preview("settings-playback", Screen.Settings, "Playback", tvOnly),
        preview("settings-subs", Screen.Settings, "Subs", tvOnly),
        preview("settings-display", Screen.Settings, "Display"),
        preview("settings-addons", Screen.Settings, "Addons"),
        CatalogPage("settings-addons-installed", Screen.Settings, tvOnly) { surface ->
            surface.Themed {
                TvSettingsFixture(false, installedAddons, setOf("addon:1", "addon:3"), false, null, null, {}, { _, _ -> }, {}, {}, null,
                    initialSection = TvSettingsSection.Addons)
            }
        },
        preview("settings-sources", Screen.Settings, "Sources", tvOnly),
        preview("settings-parental", Screen.Settings, "Parental", tvOnly),
        preview("settings-account", Screen.Settings, "Account", tvOnly),
        preview("settings-signout", Screen.Settings, "SignOut"),
        preview("settings-about", Screen.Settings, "About", tvOnly),
    )

    fun on(surface: TestSurface): List<CatalogPage> = selected().filter { it.on(surface) }

    fun selected(): List<CatalogPage> {
        val only = System.getenv("VIPTV_PAGES")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        return if (only.isNullOrEmpty()) pages else pages.filter { it.name in only }
    }
}
