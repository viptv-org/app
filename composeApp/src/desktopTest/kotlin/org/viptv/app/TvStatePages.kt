@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.SlidersHorizontal
import org.viptv.app.components.*
import org.viptv.app.connection.*
import org.viptv.app.downloads.DownloadState
import org.viptv.app.features.browse.TvBrowseScreen
import org.viptv.app.features.entry.*
import org.viptv.app.features.details.EPISODE_JUMP_FIELD_LABEL
import org.viptv.app.features.details.EPISODE_JUMP_GO
import org.viptv.app.features.details.EpisodeJumpDialog
import org.viptv.app.features.history.ResumePositionDialog
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.CardActions
import org.viptv.app.features.home.CardMenu
import org.viptv.app.features.live.*
import org.viptv.app.features.player.*
import org.viptv.app.features.search.TvSearchScreen
import org.viptv.app.features.settings.*
import org.viptv.app.features.sources.SourceDetailsPanel
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourcesScreen
import org.viptv.app.features.sources.qualityLabel
import org.viptv.app.player.PlaybackOffsets
import org.viptv.app.player.SubtitleSyncSession
import org.viptv.app.player.TimingOffsets
import org.viptv.app.preview.PreviewLive
import org.viptv.app.preview.PreviewTvLive
import org.viptv.app.state.*
import org.viptv.app.updates.UpdateNotice
import org.viptv.engine.wire.AddonFailure
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation

internal class TvStatePage(val name: String, val open: List<String> = emptyList(), val content: @Composable BoxScope.(scale: Float) -> Unit)

internal object TvStatePages {
    const val CHIPS = "filter-chips"
    const val SOURCE_LABELS = "source-labels"
    const val TEXT_CHIP = "Year"
    const val SELECT_CHIP = "Genre"
    const val TOGGLE_CHIP = "Free only"
    const val ACTION_CHIP = "Organize"
    private const val UNREACHABLE = "VIPTV can't reach your server. Check that this TV is connected to the internet and try again."

    private val profile = Profile("2", "Sam", null)
    private val locked = Profile("3", "Alex", null, locked = true)
    private val policy = KidsPolicy(enabled = true, max_age = 10)
    private val server = ServerProfile("2", "Sam", kids = true, max_age = 10)
    private val card = Card(MediaIdentity("tt-one", "movie", emptyList()), provider_id = "fixture", title = "The Glass Harbour", badges = emptyList())
    private val episodes = (1L..4L).map { FakeDownloads.episode(1, it, series = "tt-series:$it") }
    private val source = SourceCandidate("one", "addon:1", "Fixture 1080p", detail = "Fixture release", quality_height = 1080,
        presentation = SourcePresentation(provider_name = "Fixture", source_id = "Fixture"))
    val labelledSources = listOf(
        labelled("cached", "[TB+] Harbour", 2160, gigabytes = 18.4, range = listOf("hdr")),
        labelled("waiting", "[RD⏳] Lantern", 2160, gigabytes = 57.2, audio = listOf("dubbed", "dual"), range = listOf("dv", "hdr"), release = "remux"),
        labelled("plain", "Harbour", 1080, delivery = "torrent"),
        labelled("cam", "[AD+] Lantern", 720, gigabytes = 1.4, release = "cam", threeD = true),
    )
    private val addon = IntegrationConnection("addon:1", "stremio", "1", null, "Fixture add-on", true, 1, emptyList())
    private val surf = LiveSurfChannel(org.viptv.engine.wire.LiveChannel("ch-1", "conn",
        Card(MediaIdentity("ch-1", "channel", emptyList()), provider_id = "conn", title = "Harbour News", badges = emptyList()), group_name = "News"), 101)
    private val skip = TvSkipRange(0, 30_000, TvSkipKind.Intro)
    private val xtream = XtreamConnection(1, "Fixture lineup", XtreamScopes(true, true, true, true), true,
        XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(1200, 300, 40)))
    private val devices = AccountDevices(AccountIdentity("1", "viewer", "Viewer", "member"),
        listOf(AccountDevice("tv", "This TV", "device", 1791982800, current = true, can_sign_out = false, client = "android-tv/1.42.0", can_rename = true),
            AccountDevice("phone", "Phone", "device", 1791982800, current = false, can_sign_out = true, client = "android/1.42.0", can_rename = true)),
        can_sign_out_all = true, can_sign_out_others = true)
    private val keyed = SourceIntegrationSchema("fixture", "Fixture source", "Needs configuration", runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("server", "Server"), SourceCredentialField("username", "Username")),
        provider_choices = List(6) { SourceProviderChoice("p$it", "Provider $it") })
    private val organize = LiveOrganizeState(
        settings = LiveViewSettings(mode = "raw", activeLineupId = "one", combineSources = true, autoEpgHeal = false),
        presets = listOf(LiveLineupPreset("one", "Fixture lineup", "US", "Every channel in order", channelCount = 477, categoryCount = 14)),
        categories = listOf(LiveCategoryRuleItem("m3u:1", "First", "c1", "News", channelCount = 115),
            LiveCategoryRuleItem("m3u:1", "First", "c2", "Sports", channelCount = 40)),
        loaded = true)

    private val titles = ParentTitlesState("2", "Sam", loaded = true, blockedLoaded = true)
    private val names = listOf("The Glass Harbour", "Paper Tides", "The Long Orchard", "Quiet Orbit", "Harbor Lights", "Lantern Street")
    const val LONG_TITLE = "The Unlikely Voyage of the Lighthouse Keeper’s Daughter and the Seven Quiet Harbours That Waited Beyond the Northern Fog"

    private fun result(id: String, title: String, kind: String = "movie", blocked: Boolean = false, message: String? = null) =
        ParentTitleItem(Card(MediaIdentity(id, kind, emptyList()), provider_id = "fixture", title = title, badges = emptyList()),
            approval_supported = message == null, message = message, blocked = blocked)

    private fun results(vararg items: ParentTitleItem) = titles.copy(query = "harbour", searched = true,
        rows = listOf(ParentTitleRow("addon-1", "Fixture add-on", "stremio", 1, items = items.toList())))

    private fun labelled(id: String, name: String, height: Long, gigabytes: Double? = null, audio: List<String> = emptyList(), range: List<String> = emptyList(),
        release: String? = null, threeD: Boolean = false, delivery: String = "direct") =
        SourceCandidate(id, "addon:$id", name, detail = "The Glass Harbour 2026 ${height}p", quality_height = height, audio_flags = audio, dynamic_range = range,
            release_type = release, three_d = threeD, delivery = delivery,
            presentation = SourcePresentation(provider_name = name.substringAfter("] "), size_bytes = gigabytes?.let { (it * (1L shl 30)).toLong() }))

    @Composable private fun Titles(state: ParentTitlesState, busy: Boolean = false, error: String? = null) =
        Settings(TvSettingsSection.Parental) { first, _, scale ->
            ParentTitlesSettings(state, busy, error, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, first, television = true, scale = scale)
        }

    private val genres = listOf("Action", "Comedy", "Drama").map { SelectOption(it.lowercase(), it) }

    @Composable private fun requester() = remember { FocusRequester() }

    @Composable private fun XtreamPage(connection: XtreamConnection?) = Settings(TvSettingsSection.Sources) { _, _, scale ->
        TvXtreamPage(connection, creating = connection == null, defaultLive = false, busy = false, error = null, canManage = true, manageNote = "",
            scale = scale, close = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
            sync = {}, setDefault = {}, remove = {})
    }

    @Composable private fun Organize() = TvLiveOrganizeScreen(organize, {}, {}, {}, { _, _, _ -> }, { _, _ -> }, { _, _, _ -> },
        { _, _, _ -> }, {}, {}, {}, {})

    @Composable private fun Settings(section: TvSettingsSection,
        profilePage: (@Composable (FocusRequester, FocusRequester, Float, (TvSettingsSection) -> Unit) -> Unit)? = null,
        tvDevices: (@Composable (FocusRequester, FocusRequester, Float, () -> Unit) -> Unit)? = null,
        page: (@Composable (FocusRequester, FocusRequester, Float) -> Unit)? = null) =
        TvSettingsFixture(false, listOf(addon), setOf("addon:1"), false, null, null, {}, { _, _ -> }, {}, {}, profile, initialSection = section,
            account = TvAccountInfo("Viewer", "viewer", "member"), accountRequested = {}, profilePage = profilePage, tvDevices = tvDevices,
            parental = page.takeIf { section == TvSettingsSection.Parental },
            vodMatches = page.takeIf { section == TvSettingsSection.VodMatches },
            gateways = page.takeIf { section == TvSettingsSection.Gateways },
            sourceIntegrations = page.takeIf { section == TvSettingsSection.Sources })

    val shell = listOf(
        TvStatePage("profile-menu", listOf("Profile menu")) { TopNavigation(Screen.Home, true, {}, profile) },
        TvStatePage("title-menu") { scale ->
            Box(Modifier.align(Alignment.Center)) {
                CardMenu(card, saved = false, removal = null, actions = CardActions(play = {}, toggleSave = {}, isSaved = { false }),
                    onDismiss = {}, onPlay = {}, onInfo = {}, onToggleSave = {}, scale = scale, television = true)
            }
        },
        TvStatePage("update-notice") { UpdateNotice("Update available", "VIPTV 2.0 is available.", "Update", "Later", {}, {}, true) },
        TvStatePage("crash-notice") { CrashReportNotice(true, {}, {}) },
        TvStatePage("removed-notice") { NoticeToast(AppNotice(REMOVED_FROM_MY_LIST, NoticeAction.Undo, 1L), true, false, {}, {}) },
        TvStatePage("offline-banner") { TvOfflineBanner(OfflineStatus(OfflineCause.ServerUnreachable, retry = {}), null) },
        TvStatePage("offline-page") { scale -> OfflinePage(OfflineStatus(OfflineCause.ServerUnreachable, retry = {}), PageStateLayout.Tv, {}, scale) },
    )

    val lists = listOf(
        TvStatePage(CHIPS) { scale ->
            CompositionLocalProvider(LocalTvScale provides scale) {
                Box(Modifier.padding(start = 96.dp * scale, top = 200.dp * scale)) {
                    FilterBar(Modifier, 0.dp, clear = {}) {
                        item(key = "select") { SearchableSelect(SELECT_CHIP, genres, listOf("drama"), {}) }
                        item(key = "text") { TextSelect(TEXT_CHIP, "1999", {}, number = true) }
                        item(key = "toggle") { ToggleSelect(TOGGLE_CHIP, true, {}) }
                        item(key = "action") { ActionChip(ACTION_CHIP, Lucide.SlidersHorizontal, {}) }
                    }
                }
            }
        },
        TvStatePage("browse-filters", listOf("Catalog")) { TvBrowseScreen(TvCardFixtures.posters(), false, {}, controls = TvCardFixtures.controls) },
        TvStatePage("browse-addon-failure") { TvBrowseScreen(TvCardFixtures.posters(), false, {}, controls = TvCardFixtures.controls,
            failures = listOf(AddonFailure(1, "Fixture add-on", "timeout"))) },
        TvStatePage("browse-failed") { TvBrowseScreen(emptyList(), false, {}, controls = TvCardFixtures.controls, error = "Can't load titles", retry = {}) },
        TvStatePage("browse-page-error") { TvBrowseScreen(TvCardFixtures.posters().take(4), false, {}, controls = TvCardFixtures.controls,
            more = {}, pageError = "Can't load more") },
        TvStatePage("search-recents") { TvSearchScreen("", emptyList(), emptyList(), false, null, {}, {}, {},
            recentSearches = listOf("harbour", "glass"), trendingSearches = listOf("lantern", "orchard")) },
        TvStatePage("search-failed") { TvSearchScreen("harbour", emptyList(), emptyList(), false, "Can't search right now", {}, {}, {}, retry = {}) },
        TvStatePage("history-rows") {
            TvHistoryScreen(listOf(card, card.copy(identity = card.identity.copy(id = "second"), title = "The Long Orchard")).map {
                HistoryDisplay(HistoryEntry(it, 1L), "Today", 12.0, 48.0, watched = false, resumeActive = true,
                    completionOnly = false, watchDateKnown = true)
            }, false, null, {}, {})
        },
        TvStatePage(SOURCE_LABELS) {
            TvSourcesScreen(card, labelledSources, busy = false, error = null, choose = {}, back = {},
                info = labelledSources.associate { it.id to TvSourceInfo(it.qualityLabel()) }, groups = SourceGroups.of(listOf("cached"), "cached"),
                failed = listOf("cam"), playingSource = "plain", downloadedSources = mapOf("cached" to FakeDownloads.item(card, DownloadState.Completed)))
        },
        TvStatePage("source-details") { scale -> SourceDetailsPanel(source, true, scale) {} },
        TvStatePage("source-details-long") { scale ->
            SourceDetailsPanel(source.copy(detail = List(40) { "Line ${it + 1} of the add-on's own text" }.joinToString("\n")), true, scale) {}
        },
        TvStatePage("episode-jump", listOf(EPISODE_JUMP_FIELD_LABEL)) { scale -> EpisodeJumpDialog(scale, {}) { false } },
        TvStatePage("episode-jump-error", listOf(EPISODE_JUMP_FIELD_LABEL, EPISODE_JUMP_GO)) { scale -> EpisodeJumpDialog(scale, {}) { false } },
        TvStatePage("resume-position") { scale -> ResumePositionDialog(720, 2880.0, {}, {}, television = true, scale = scale) },
    )

    val live = listOf(
        TvStatePage("live-filters") {
            TvLiveScreen(PreviewTvLive.channels, PreviewLive.now, {}, PreviewTvLive.categories, groupChanged = {}, favoriteChanged = {},
                favoritesFilter = {}, sources = mapOf("m3u:1" to "First", "m3u:2" to "Second"), selectedSource = "m3u:1", sourceChanged = {},
                searchChanged = {}, organize = {})
        },
        TvStatePage("live-empty") { TvLiveScreen(emptyList(), PreviewLive.now, {}, emptyList(), sourceIntegrations = {}) },
        TvStatePage("live-failed") { TvLiveScreen(emptyList(), PreviewLive.now, {}, emptyList(), noChannelsReason = "Can't load channels", noChannelsRetry = {}) },
        TvStatePage("live-notice") { TvLiveScreen(PreviewTvLive.channels, PreviewLive.now, {}, PreviewTvLive.categories,
            statusNotice = "The guide is out of date", noticeRetry = {}) },
        TvStatePage("organize") { Organize() },
        TvStatePage("organize-categories", listOf("Categories")) { Organize() },
        TvStatePage("channel-banner") { scale ->
            TvChannelBanner(surf, null, emptyList(), 1_796_869_800_000L, scale, Modifier.align(Alignment.BottomCenter))
        },
    )

    val player = listOf(
        TvStatePage("player-episodes") { scale -> TvPlayerEpisodePicker(episodes, scale, episodes[1], {}, {}) },
        TvStatePage("player-next-episode") { scale -> TvNextEpisode(episodes[0], episodes[1], scale, {}, {}, reduceMotion = true) },
        TvStatePage("player-still-watching") { scale -> TvStillWatching("The Glass Harbour", episodes[1], scale, {}, {}) },
        TvStatePage("player-end") { scale -> PlaybackEndPanel(tvEndStyle(scale), card, {}, {}, {}) },
        TvStatePage("player-failure") { scale ->
            PlayerFailurePage(tvFailureStyle(scale), "Can’t play this title", primary = PlayerFailureAction("Try again", null, {}),
                choose = chooseSourceAction {}, back = {})
        },
        TvStatePage("player-slate-notice") { scale -> TvSlateNotice("Fixture", scale, {}, {}, requester(), requester()) },
        TvStatePage("player-audio-notice") { scale -> TvAudioNotice("This source has no audio.", scale, {}, requester()) },
        TvStatePage("player-skipped") { scale -> TvSkippedNotice(SkipRun(listOf(skip)), scale) {} },
        TvStatePage("player-sync") { scale ->
            PlaybackSyncOverlay(SyncKind.Audio, remember { PlaybackOffsets(TimingOffsets(audioUs = 300_000), SubtitleSyncSession()) }, {},
                scale = scale, tv = true)
        },
    )

    val settings = listOf(
        TvStatePage("settings-profile") {
            Settings(TvSettingsSection.Profile, profilePage = { first, sidebar, scale, _ ->
                TvProfileSettingsPage(ProfilePageValues(profile = profile, local = false, kids = true, maxAge = 10, policy = policy,
                    householdPinConfigured = true, householdUnlocked = true), false, null, 0L, null, ProfilePageActions(), scale, first, sidebar) {}
            })
        },
        TvStatePage("settings-devices", listOf("Devices & sessions")) {
            Settings(TvSettingsSection.Account, tvDevices = { first, sidebar, scale, back ->
                TvAccountDevices(devices, false, null, {}, scale, first, sidebar, back)
            })
        },
        TvStatePage("settings-titles-loading") { Titles(ParentTitlesState("2", "Sam"), busy = true) },
        TvStatePage("settings-titles-empty") { Titles(titles) },
        TvStatePage("settings-titles-failed") { Titles(ParentTitlesState("2", "Sam"), error = UNREACHABLE) },
        TvStatePage("settings-titles-approved") {
            Titles(titles.copy(approved = names.map { ApprovedTitle(it, "movie", it) }))
        },
        TvStatePage("settings-titles-blocked") {
            Titles(titles.copy(blocked = names.map { BlockedTitle(it, "series", it) }, notice = "Quiet Orbit is blocked for Sam."))
        },
        TvStatePage("settings-titles-season") {
            Titles(results(result("kitsu:11", "Quiet Orbit: Season 2", "series", blocked = true), result("tt1", "Quiet Orbit", "series", blocked = true),
                result("tt2", "The Glass Harbour")).copy(blocked = listOf(BlockedTitle("tt1", "series", "Quiet Orbit"))))
        },
        TvStatePage("settings-titles-long") {
            Titles(results(result("tt1", LONG_TITLE), result("private:1", "The Glass Harbour", message = "This title cannot be approved"))
                .copy(approved = listOf(ApprovedTitle("tt3", "series", LONG_TITLE)), blocked = listOf(BlockedTitle("tt4", "movie", LONG_TITLE))))
        },
        TvStatePage("settings-titles-confirm", listOf("Block title")) { Titles(results(result("tt2", "The Glass Harbour"))) },
        TvStatePage("settings-vod") {
            Settings(TvSettingsSection.VodMatches) { first, sidebar, scale ->
                TvVodMatchesSettings(VodMatchesState(providers = listOf(VodMatchProvider(1, "Fixture")),
                    rows = listOf(VodMatchRow("vod:1", 1, "movie", "The Glass Harbour", 2016)), loaded = true),
                    scale, first, sidebar, {}, {}, {}, {}, {}, {}, {}, {}, {})
            }
        },
        TvStatePage("settings-gateways") {
            Settings(TvSettingsSection.Gateways) { first, sidebar, scale ->
                TvGatewaySettings(GatewaySnapshot(listOf(Gateway("g1", "Fixture gateway", "https://gateway.example.invalid/", "namespace", 100, true, 3, can_manage = true))),
                    mapOf("g1" to GatewayCheck(ready = true, version = 1, available = GatewayCapacity(4, 4, 4))),
                    false, null, null, null, {}, {}, { _, _ -> }, scale, first, sidebar)
            }
        },
        TvStatePage("settings-xtream") {
            Settings(TvSettingsSection.Sources) { first, sidebar, scale ->
                TvSourceIntegrations(SourceIntegrationSnapshot(listOf(keyed)), true, false, null, {}, { _, _, _ -> }, {}, scale, first, sidebar,
                    profileName = "Sam", canManage = true, serverMode = true, connections = listOf(xtream), connectionsError = null, defaultLive = 1, notice = null,
                    xtreamCanManage = true, manageNote = "", createXtream = { _, _, _, _, _, _ -> }, updateXtream = { _, _, _, _ -> },
                    replacePassword = { _, _, _ -> }, sync = {}, check = {}, setDefault = {}, removeXtream = {})
            }
        },
        TvStatePage("settings-xtream-page") { XtreamPage(xtream) },
        TvStatePage("settings-xtream-add") { XtreamPage(null) },
        TvStatePage("settings-xtream-edit", listOf("Edit name and content")) { XtreamPage(xtream) },
        TvStatePage("settings-xtream-password", listOf("Replace password")) { XtreamPage(xtream) },
        TvStatePage("settings-xtream-delete", listOf("Remove connection")) { XtreamPage(xtream) },
        TvStatePage("settings-source-form") { scale -> TvSourceIntegrationPage(keyed, false, null, {}, {}, scale, "Sam") },
        TvStatePage("settings-addons-unpaired") { Settings(TvSettingsSection.Addons) },
        TvStatePage("settings-addon-address") { scale -> TvAddonEntryPage("", {}, false, scale, true, {}, {}) },
        TvStatePage("settings-addon-install") { scale ->
            TvAddonInstallConfirm(address = "https://addon.example.invalid/manifest.json", profileName = "Sam", local = false, busy = false, scale = scale,
                confirm = {}, cancel = {}, preview = AddonInstallPreview(address = "https://addon.example.invalid/manifest.json", name = "Fixture add-on"))
        },
        TvStatePage("settings-addon-manage") { scale ->
            TvAddonManageDialog(addon, true, configurable = true, busy = false, scale = scale, toggle = {}, reconfigure = {}, remove = {}, dismiss = {},
                reorderable = true, moveUp = {}, moveDown = {})
        },
        TvStatePage("settings-addon-remove") { scale -> TvAddonRemoveDialog(addon, false, false, false, scale, {}, {}) },
        TvStatePage("settings-addon-configure") { scale ->
            TvAddonConfigureDialog(AddonConfigureRequest("addon:1", "Fixture add-on", "https://addon.example.invalid/configure", 300), scale, {}, {})
        },
        TvStatePage("settings-choice") { scale -> TvSettingsChoiceDialog(TvSettingsChoice("Subtitle language", listOf("English", "French", "German"), "French") {}, scale) {} },
        TvStatePage("settings-notice") { scale -> TvNoticeDialog(scale, "Notice", "Saved on this TV", onDismiss = {}) },
        TvStatePage("settings-parent-pin") { scale -> TvParentPinDialog("save", false, false, null, {}, { _, _ -> }, scale = scale) },
        TvStatePage("settings-kids-policy") { scale -> TvKidsPolicyDialog(server, policy, true, false, null, {}, {}, scale = scale) },
        TvStatePage("settings-leave-pin") { scale -> TvLeavePinDialog("Sam", true, false, null, {}, { _, _ -> }, scale = scale) },
        TvStatePage("settings-profile-name") { scale -> TvProfileNameDialog("Sam", true, false, null, {}, { _, _ -> }, scale = scale) },
        TvStatePage("settings-maturity") { scale -> TvMaturityLimitDialog(policy, false, null, {}, { _, _, _ -> }, scale = scale) },
        TvStatePage("settings-delete-profile") { scale -> TvDeleteProfileDialog("Sam", true, false, null, {}, {}, scale = scale) },
    )

    val entry = listOf(
        TvStatePage("signin-code") { scale -> TvSignInCodePanel(SignInCodeChallenge("viewer", false, null, 0, {}, {}, {}), scale) },
        TvStatePage("signin-password") { scale -> TvPasswordPanel("https://tv.example.invalid", false, null, scale, { _, _, _ -> }, usePhone = {}) },
        TvStatePage("signin-server") { scale -> TvServerAddressDialog("https://tv.example.invalid", null, scale, {}, {}, {}) },
        TvStatePage("profile-rename") { scale ->
            TvProfileEditDialog(TvProfileEditAction.Name, profile, false, {}, { _, _ -> }, { _, _ -> }, {}, scale = scale)
        },
        TvStatePage("profile-lock") { scale -> TvProfileLockDialog(profile, false, null, scale, {}, { _, _ -> }) },
        TvStatePage("profile-add", listOf("Add a profile")) {
            ProfilesScreen(listOf(profile), busy = false, error = null, local = true, managing = false, compact = false, desktop = false,
                select = {}, edit = {}, manage = {}, done = {}, create = {}, television = true)
        },
        TvStatePage("profile-avatar-pin") { AvatarPicker(locked, false, AvatarPickerLayout.Television, {}, { _, _ -> }) },
        TvStatePage("profile-avatar") { AvatarPicker(profile, false, AvatarPickerLayout.Television, {}, { _, _ -> }) },
        TvStatePage("profile-setup") {
            ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Avatar), false, null,
                AvatarPickerLayout.Television, ProfileSetupActions({}, {}, {}, {}, {}))
        },
        TvStatePage("profile-setup-name") {
            ProfileSetupScreen(ProfileSetup(ProfileSetupPurpose.FirstProfile, "Sam", ProfileSetupStep.Name), false, UNREACHABLE,
                AvatarPickerLayout.Television, ProfileSetupActions({}, {}, {}, {}, {}, changeServer = {}))
        },
        TvStatePage("splash-failed") { TvSplash({}, UNREACHABLE, {}) },
        TvStatePage("signin-other-server") { scale ->
            TvSignInChoice(scale, local = {}, kept = ServerReturn(KeptServer("https://tv.example.invalid", device = false, restricted = false),
                downloads = true, television = true) {}) {}
        },
        TvStatePage("profiles-change-server") {
            ProfilesScreen(listOf(profile, locked), busy = false, error = null, local = true, managing = false, compact = false, desktop = false,
                select = {}, edit = {}, manage = {}, done = {}, create = {}, television = true, changeServer = {})
        },
        TvStatePage("profile-pin-change-server") {
            AboveChangeServer({}, true, remember { TvBannerFocus() }) {
                ProfilePinScreen(locked, false, false, UNREACHABLE, {}, {}, television = true)
            }
        },
    )
}
