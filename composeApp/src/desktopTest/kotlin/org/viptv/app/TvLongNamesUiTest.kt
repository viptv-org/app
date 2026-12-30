@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.viptv.app.components.LocalMarqueeWait
import org.viptv.app.components.frameDelay
import org.viptv.app.components.LocalReducedMotion
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.TvCalendarRow
import org.viptv.app.features.details.TvEpisodeCard
import org.viptv.app.features.entry.TvEntryOption
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.home.MediaCard
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.TvLiveOrganizeScreen
import org.viptv.app.features.live.LiveGuideChannelCell
import org.viptv.app.features.live.LiveGuideMark
import org.viptv.app.features.live.LiveGuideProgrammeBlock
import org.viptv.app.features.live.LiveGuideRowHeight
import org.viptv.app.features.live.LiveGuideType
import org.viptv.app.features.live.LivePreview
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LiveSurfChannel
import org.viptv.app.features.live.LocalLiveGuideType
import org.viptv.app.features.live.TvChannelBanner
import org.viptv.app.features.player.StartupProgressScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerBuffer
import org.viptv.app.features.player.TvPlayerControls
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.features.remote.TvDeviceDetailsPanel
import org.viptv.app.features.remote.TvDevicePickerPanel
import org.viptv.app.features.remote.TvRemoteOverlay
import org.viptv.app.features.remote.VizioRemoteEngine
import org.viptv.app.features.search.TvSearchChannel
import org.viptv.app.features.settings.*
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.connection.AccountDevice
import org.viptv.app.connection.AccountDevices
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.connection.Gateway
import org.viptv.app.connection.GatewayCapacity
import org.viptv.app.connection.GatewayCheck
import org.viptv.app.connection.GatewaySnapshot
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.LiveCategoryRuleItem
import org.viptv.app.connection.LiveLineupPreset
import org.viptv.app.connection.LiveLineupPreview
import org.viptv.app.connection.LiveLineupSample
import org.viptv.app.connection.LiveLineupSampleStream
import org.viptv.app.connection.LiveViewSettings
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.SourceProviderChoice
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamRefreshCounts
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.LiveOrganizeState
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupStage
import org.viptv.app.state.VodMatchForm
import org.viptv.app.state.VodMatchProvider
import org.viptv.app.state.VodMatchRow
import org.viptv.app.state.VodMatchesState
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.IntegrationConnection
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.viptv.engine.wire.VizioControllerOutput
import org.viptv.engine.wire.VizioControllerOutputKind
import androidx.compose.ui.unit.sp

@TestTimeout(300)
class TvLongNamesUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Case(val name: String, val focus: Boolean, val focusLabel: String? = null,
        val prepare: ((ImageComposeScene) -> Unit)? = null, val content: @Composable BoxScope.(FocusRequester) -> Unit)

    private var focusManager: FocusManager? = null

    private val origin = 1_796_869_800_000L
    private val nowMillis = origin + 24 * 60_000L
    private val longChannel = "Sky Sports Main Event Ultra HD Premier League Extra Channel"
    private val longProgramme = "Premier League Live: Manchester United versus Tottenham Hotspur from Old Trafford"
    private val longTitle = "The Extraordinarily Long Adventures of a Title That Never Ends In Any Reasonable Width"
    private val longEpisode = "A Very Long Episode Title That Keeps Going Well Past the Card Edge"
    private val longSource = "Torrentio Premium Debrid Cached Ultra Remux Collection Provider"
    private val longRowTitle = "$longTitle $longTitle"
    private val longDetail = "A Very Long Credential Field Label That Needs To Read In Full When Its Integration Is Focused"
    private val longProvider = "Home Xtream IPTV Provider With An Extremely Long Subscription Name That Overflows The Row"
    private val longKind = "A Very Long Media Kind Label That Overflows The Watch State Line"
    private val longDeviceName = "Living Room $longRowTitle"
    private val longSubtitle = "A detail line long enough to need the marquee while its entry is focused $longProvider"
    private val longStream = "xtream:1 | US | ESPN FHD Ultra Sports Channel Main Event Feed Backup"

    private fun card(id: String, title: String, subtitle: String? = null, type: String = "movie") =
        Card(MediaIdentity(id, type, emptyList()), provider_id = "conn", title = title, subtitle = subtitle, badges = emptyList())

    private fun guideChannel(name: String) = LiveChannel(card("ch-1", name, type = "channel"), number = "101", category = "Sports and Entertainment Worldwide Network")

    private fun surf(number: Long, name: String) = LiveSurfChannel(
        org.viptv.engine.wire.LiveChannel("ch-$number", "conn", card("ch-$number", name, type = "channel"), group_name = "Sports"), number)

    private val bannerProgrammes = listOf(
        org.viptv.engine.wire.LiveProgram("p", longProgramme, start_millis = origin - 20 * 60_000L, end_millis = origin + 100 * 60_000L),
        org.viptv.engine.wire.LiveProgram("n", "Match of the Day Extended Highlights and Analysis Special", start_millis = origin + 100 * 60_000L, end_millis = origin + 160 * 60_000L))

    @Composable private fun LiveCanvas(content: @Composable () -> Unit) {
        val outer = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(outer.density * S, outer.fontScale), LocalLiveGuideType provides LiveGuideType.Tv, content = content)
    }

    private val surfaces: List<Case> = listOf(
        Case("guide-channel", focus = false) {
            LiveCanvas {
                LiveGuideChannelCell(guideChannel(longChannel), LiveGuideMark.Lit, Modifier.padding(96.dp), onClick = {})
            }
        },
        Case("guide-programme", focus = false) {
            LiveCanvas {
                LiveGuideProgrammeBlock(LiveProgram("p", longProgramme, 0, 60), LiveGuideMark.Lit, onNow = true,
                    Modifier.padding(96.dp).width(420.dp).height(LiveGuideRowHeight), onClick = {})
            }
        },
        Case("live-preview", focus = false) {
            LiveCanvas {
                Box(Modifier.padding(96.dp).width(900.dp)) {
                    LivePreview(guideChannel(longChannel), LiveProgram("p", longProgramme, 0, 600), 30, watch = {}, favourite = null)
                }
            }
        },
        Case("channel-banner", focus = false) {
            TvChannelBanner(surf(145, longChannel), surf(802, "TSN+ 7 · 2026 Global Lacrosse Games: Canada vs USA"),
                bannerProgrammes, nowMillis, S, Modifier.align(Alignment.BottomCenter))
        },
        Case("calendar-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp).width(550.dp)) {
                TvCalendarRow(CalendarEntry("c", "Mon", "9:00 PM", card("s", longTitle, type = "series"), subtitle = "S2 E4 · $longEpisode"),
                    S, selected = false, first = requester, up = null, right = remember { FocusRequester() }, focus = {}, open = {}, nowMillis = nowMillis)
            }
        },
        Case("search-card", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                MediaCard(card("m", longTitle, subtitle = "2026 · A subtitle long enough to need the marquee too"), (212 * S).toInt(), portrait = true, showLabels = true, labelScale = S * 1.7f, open = {},
                    modifier = Modifier.focusRequester(requester))
            }
        },
        Case("search-channel", focus = true) { requester ->
            Box(Modifier.padding(48.dp).focusRequester(requester)) {
                TvSearchChannel(card("ch", longChannel, subtitle = longProgramme, type = "channel"), S, open = {})
            }
        },
        Case("player-controls", focus = true) { requester ->
            val state = remember { TvPlayerState(null, emptyList(), TvPlayerScene.Controls, card("t", longTitle, subtitle = "S2 E4 · $longEpisode", type = "series")) }
            TvPlayerControls(state, card("t", longTitle, subtitle = "S2 E4 · $longEpisode", type = "series"),
                TvPlaybackExtras(sourceQuality = "2160p Dolby Vision HDR10+ Atmos Remux", endTime = "11:42 PM", nextEpisode = card("e5", longEpisode, type = "series")), S,
                remember { FocusRequester() }, remember { FocusRequester() }, requester, paused = false, toggle = {}, previewCommand = null,
                chooseSources = {}, playEpisode = {})
        },
        Case("player-startup", focus = false) {
            StartupProgressScreen(StartupProgress(StartupStage.entries.first(), .4f, "Finding the best source for $longTitle"), card("t", longTitle),
                artWidth = 640.dp * S, artMaxHeight = 420.dp * S, titleSize = (44 * S).sp, statusSize = (30 * S).sp, statusGap = 56.dp * S, backdrop = true, cancelHint = true)
        },
        Case("player-buffer", focus = false) {
            TvPlayerBuffer(card("t", longTitle), TvPlaybackExtras(sourceLabel = longSource, sourceQuality = "2160p"), S)
        },
        Case("episode-card", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvEpisodeCard(card("e", longEpisode, type = "series"), S, {}, {}, requester, remember { FocusRequester() })
            }
        },
        Case("source-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp).width(700.dp)) {
                TvSourceRow(SourceCandidate("s1", "addon:1", longSource, detail = "[Torrentio] 4K", quality_height = 2160,
                    presentation = SourcePresentation(provider_name = longSource, source_id = "Torrentio")), TvSourceInfo("2160p"), S, requester, true, {})
            }
        },

        Case("account-device-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvAccountDevices(
                    snapshot = AccountDevices(
                        account = AccountIdentity("1", "viewer", "Viewer", "member"),
                        devices = listOf(AccountDevice("tv", longRowTitle, "device", 1791982800, current = true, can_sign_out = false,
                            client = "android-tv/1.42.0", profile_name = longProvider, can_rename = true)),
                        can_sign_out_all = true, can_sign_out_others = true),
                    busy = false, error = null, load = {}, scale = S, first = requester,
                    sidebar = remember { FocusRequester() }, back = {})
            }
        },
        Case("addon-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvAddonSettingsFixture(
                    addons = listOf(IntegrationConnection("addon:1", "stremio", "1", null, longRowTitle, true, 1, emptyList())),
                    enabled = setOf("addon:1"), local = false, busy = false, scale = S, initial = requester,
                    sidebar = remember { FocusRequester() },
                    info = mapOf("addon:1" to TvAddonInfo(subtitle = longProvider, color = 0xFF3D6C88, letter = "F")),
                    toggle = { _, _ -> }, install = {}, manage = true)
            }
        },
        Case("addon-install-preview", focus = false) {
            TvAddonInstallConfirm(
                address = "https://a-very-long-addon-address-for-testing.example/manifest.json",
                profileName = "Viewer", local = false, busy = false, scale = S,
                confirm = {}, cancel = {},
                preview = AddonInstallPreview(address = "https://a-very-long-addon-address-for-testing.example/manifest.json", name = longRowTitle))
        },
        Case("gateway-capacity", focus = false, focusLabel = "Ready ·") { _ ->
            Box(Modifier.padding(48.dp).width(260.dp)) {
                TvGatewaySettings(
                    snapshot = GatewaySnapshot(listOf(Gateway("g1", longRowTitle, "https://gateway.example.invalid/", "namespace", 100, true, 3, can_manage = true))),
                    checks = mapOf("g1" to GatewayCheck(ready = true, version = 1, available = GatewayCapacity(2147483647, 2147483647, 2147483647))),
                    busy = false, error = null, errorCode = null, loadError = null,
                    refresh = {}, check = {}, setEnabled = { _, _ -> }, scale = S,
                    first = null, left = remember { FocusRequester() })
            }
        },
        Case("source-provider", focus = false, focusLabel = "Custom Provider") { _ ->
            Box(Modifier.padding(48.dp)) {
                TvSourceIntegrationPage(
                    schema = SourceIntegrationSchema("custom-provider", longRowTitle, "Ready", runtime_enabled = true,
                        provider_choices = listOf(SourceProviderChoice("custom-provider", "Custom Provider With An Extremely Long Name That Needs To Read In Full While Its Tile Is Focused"))),
                    busy = false, error = null, back = {}, save = {}, scale = S, profileName = "Viewer")
            }
        },
        Case("source-integration-card", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvSourceIntegrationList(
                    snapshot = SourceIntegrationSnapshot(listOf(SourceIntegrationSchema("vsources", longRowTitle, "Ready", runtime_enabled = true,
                        credential_fields = listOf(
                            SourceCredentialField("a", longDetail),
                            SourceCredentialField("b", "$longDetail And Another Long Field Label Extension"))))),
                    loaded = true, busy = false, error = null, retry = {}, configure = {}, remove = {}, scale = S,
                    first = requester, canManage = true, showHeading = false)
            }
        },
        Case("source-integrations-xtream", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvSourceIntegrations(
                    snapshot = SourceIntegrationSnapshot(), loaded = true, busy = false, error = null, retry = {}, configure = { _, _, _ -> }, remove = {},
                    serverMode = true, connectionsError = null, scale = S, first = requester, sidebar = remember { FocusRequester() }, profileName = "Viewer", canManage = true,
                    connections = listOf(XtreamConnection(1, longRowTitle, XtreamScopes(true, true, true, true), true,
                        XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(1234567, 2345678, 3456789)))),
                    defaultLive = 1, notice = null, xtreamCanManage = true, manageNote = "",
                    createXtream = { _, _, _, _, _, _ -> }, updateXtream = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                    sync = {}, check = {}, setDefault = {}, removeXtream = {})
            }
        },
        Case("vod-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvVodMatchesSettings(
                    state = VodMatchesState(
                        providers = listOf(VodMatchProvider(1, longProvider)),
                        rows = listOf(VodMatchRow("vod:1:1", 1, "movie", longRowTitle, 1977,
                            metadataId = "tt12345678901234567890123456789012345678901234567890")),
                        loaded = true),
                    scale = S, initial = requester, sidebar = remember { FocusRequester() },
                    providerChanged = {}, typeChanged = {}, search = {}, openForm = {}, loadMore = {}, retry = {},
                    closeForm = {}, changeMetadata = {}, save = {})
            }
        },
        Case("vod-form", focus = false) { _ ->
            Box(Modifier.padding(48.dp)) {
                TvVodMatchesSettings(
                    state = VodMatchesState(
                        providers = listOf(VodMatchProvider(1, longProvider)), loaded = true,
                        form = VodMatchForm("vod:1:1", "movie", longRowTitle, longProvider, metadataId = "tt0111161")),
                    scale = S, initial = remember { FocusRequester() }, sidebar = remember { FocusRequester() },
                    providerChanged = {}, typeChanged = {}, search = {}, openForm = {}, loadMore = {}, retry = {},
                    closeForm = {}, changeMetadata = {}, save = {})
            }
        },
        Case("xtream-row", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvXtreamConnections(
                    connections = listOf(XtreamConnection(1, longRowTitle, XtreamScopes(true, true, true, true), true,
                        XtreamRefresh("succeeded", null, counts = XtreamRefreshCounts(1234567, 2345678, 3456789)))),
                    defaultLive = 1, busy = false, error = null, notice = null, canManage = true, manageNote = "", scale = S,
                    first = requester, sidebar = remember { FocusRequester() }, request = {},
                    create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                    sync = {}, setDefault = {}, remove = {})
            }
        },
        Case("xtream-page", focus = false) { _ ->
            TvXtreamPage(
                connection = XtreamConnection(1, longRowTitle, XtreamScopes(true, true, true, true), true, XtreamRefresh("succeeded", null)),
                creating = false, defaultLive = false, busy = false, error = null, canManage = true, manageNote = "", scale = S,
                close = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> }, replacePassword = { _, _, _ -> },
                sync = {}, setDefault = {}, remove = {})
        },
        Case("history", focus = false, focusLabel = "The Extraordinarily Long") { _ ->
            Box(Modifier.fillMaxSize()) {
                TvHistoryScreen(
                    history = listOf(HistoryDisplay(
                        entry = HistoryEntry(Card(MediaIdentity("h1", longKind, emptyList()), provider_id = "conn", title = longRowTitle, badges = emptyList()), 1L),
                        dayLabel = "Today", position = 12.0, duration = 48.0, watched = false, resumeActive = true,
                        completionOnly = true, watchDateKnown = false)),
                    busy = false, error = null, open = {}, clear = {})
            }
        },
        Case("organize-lineup", focus = false, focusLabel = "The Extraordinarily Long") { _ ->
            Box(Modifier.fillMaxSize()) {
                TvLiveOrganizeScreen(
                    state = LiveOrganizeState(
                        settings = LiveViewSettings(mode = "raw", activeLineupId = "us-combined", combineSources = true, autoEpgHeal = false),
                        presets = listOf(LiveLineupPreset("us-combined", longRowTitle, "US", "$longProvider $longDetail", channelCount = 477, categoryCount = 14)),
                        preview = LiveLineupPreview("us-combined", matchedChannels = 342, totalLineupChannels = 477, matchedStreams = 1248,
                            samples = listOf(LiveLineupSample(206, longRowTitle, "Sports",
                                listOf(LiveLineupSampleStream("xtream:1", "$longStream $longProvider", "exact", 100, "FHD"))))),
                        loaded = true),
                    onClose = {}, onRefresh = {}, onUpdateSettings = {}, onToggleCategory = { _, _, _ -> }, onBulkSetHidden = { _, _ -> },
                    onPreviewLineup = { _, _, _ -> }, onApplyLineup = { _, _, _ -> },
                    onStartHealthCheck = {}, onRefreshHealthCheck = {}, onPollHealthCheck = {}, onRunEpgHeal = {})
            }
        },
        Case("organize-category", focus = false, focusLabel = "Sports and Entertainment Worldwide",
            prepare = { scene -> click(scene, "Categories") }) { _ ->
            Box(Modifier.fillMaxSize()) {
                TvLiveOrganizeScreen(
                    state = LiveOrganizeState(
                        settings = LiveViewSettings(mode = "raw", activeLineupId = "us-combined", combineSources = true, autoEpgHeal = false),
                        categories = listOf(LiveCategoryRuleItem("xtream:1", "$longProvider $longDetail", "c1",
                            "Sports and Entertainment Worldwide Network Including Every Regional Sports Package $longRowTitle", channelCount = 115)),
                        loaded = true),
                    onClose = {}, onRefresh = {}, onUpdateSettings = {}, onToggleCategory = { _, _, _ -> }, onBulkSetHidden = { _, _ -> },
                    onPreviewLineup = { _, _, _ -> }, onApplyLineup = { _, _, _ -> },
                    onStartHealthCheck = {}, onRefreshHealthCheck = {}, onPollHealthCheck = {}, onRunEpgHeal = {})
            }
        },
        Case("sign-in-option", focus = true) { requester ->
            Box(Modifier.padding(48.dp)) {
                TvEntryOption(scale = S, title = longRowTitle, subtitle = longSubtitle, requester = requester, activate = {}, icon = {})
            }
        },
        Case("remote-device-picker", focus = false, focusLabel = "Living Room") { _ ->
            Box(Modifier.align(Alignment.Center).width(390.dp).height(540.dp)) {
                TvDevicePickerPanel(
                    devices = listOf(VizioTv(longDeviceName, "https://192.168.1.20:7345", "V4K55X-0804 Ultra HDR SmartCast Television Model Identifier")),
                    selectedOrigin = null, onSelect = {}, onDetails = {}, onAdd = {}, onRefreshDevice = {}, onClose = {})
            }
        },
        Case("remote-device-details", focus = false) { _ ->
            Box(Modifier.align(Alignment.BottomCenter).width(390.dp).height(540.dp)) {
                TvDeviceDetailsPanel(
                    tv = VizioTv(longDeviceName, "https://a-very-long-device-hostname-for-the-living-room-television.example:7345",
                        "V4K55X-0804 Ultra HDR SmartCast Television Model Identifier"),
                    onPairAgain = {}, onForget = {}, onClose = {})
            }
        },
        Case("remote-sheet", focus = false, focusLabel = "Living Room") { _ ->
            Box(Modifier.align(Alignment.Center).width(390.dp).height(540.dp)) {
                val scope = rememberCoroutineScope()
                TvRemoteOverlay(
                    tv = VizioTv(longDeviceName, "https://192.168.1.20:7345", "V4K55X-0804 Ultra HDR SmartCast Television Model Identifier"),
                    receiverUrl = "https://example.invalid/tv/?platform=vizio", swipeMode = false, onSwipeModeChange = {},
                    scope = scope, onClose = {}, engineFactory = { CompleteRemoteEngine() })
            }
        },
    )

    private fun scene(surface: Case, reduced: Boolean): ImageComposeScene = uiScene(1920, 1080, Density(2f)) {
        ViptvTheme(television = true) {
            focusManager = LocalFocusManager.current
            CompositionLocalProvider(LocalReducedMotion provides reduced, LocalMarqueeWait provides ::frameDelay) {
                Surface(Modifier.fillMaxSize(), color = Palette.background) {
                    Box(Modifier.fillMaxSize()) {
                        val requester = remember { FocusRequester() }
                        surface.content(this, requester)
                        if (surface.focus) LaunchedEffect(Unit) {
                            repeat(30) {
                                withFrameNanos { }
                                if (requester.requestFocus()) return@LaunchedEffect
                            }
                        }
                    }
                }
            }
        }
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun allNodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(true) }
    private fun texts(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
        .filter { it.config.contains(SemanticsProperties.Text) && it.config.contains(SemanticsActions.GetTextLayoutResult) }
    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    private fun click(scene: ImageComposeScene, label: String) {
        scene.clickWhenReady(what = "the $label tab") {
            allNodes(scene).firstOrNull { it.label() == label && it.config.contains(SemanticsActions.OnClick) }
        }
    }
    private fun SemanticsNode.layout(): TextLayoutResult? = mutableListOf<TextLayoutResult>().also { config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.singleOrNull()
    private fun TextLayoutResult.ellipsized() = (0 until lineCount).any { isLineEllipsized(it) } || multiParagraph.didExceedMaxLines

    private fun Bitmap.differs(other: Bitmap, area: Rect): Boolean {
        for (y in ceil(area.top).toInt().coerceAtLeast(0) until floor(area.bottom).toInt().coerceAtMost(height))
            for (x in ceil(area.left).toInt().coerceAtLeast(0) until floor(area.right).toInt().coerceAtMost(width))
                if (getColor(x, y) != other.getColor(x, y)) return true
        return false
    }

    private fun shot(scene: ImageComposeScene, nanos: Long, name: String? = null): Bitmap = scene.render(nanos).use { image ->
        val dir = System.getenv("VIPTV_LONG_NAMES_CAPTURE")
        if (dir != null && name != null) image.encodeToData()!!.use { File(dir).apply { mkdirs() }.resolve("$name.png").writeBytes(it.bytes) }
        Bitmap.makeFromImage(image)
    }

    private fun prepare(scene: ImageComposeScene, surface: Case) {
        var t = 0L
        repeat(3) { scene.renderFrame(t); t += FRAME }
        surface.prepare?.invoke(scene)
        if (surface.prepare != null) repeat(4) { scene.renderFrame(t); t += FRAME }
        surface.focusLabel?.let { label ->
            var step = 0
            while (step < 40 && allNodes(scene).none { it.config.getOrNull(SemanticsProperties.Focused) == true && it.label().contains(label) }) {
                focusManager?.moveFocus(FocusDirection.Next)
                repeat(2) { scene.renderFrame(t); t += FRAME }
                step++
            }
        }
        repeat(23) { scene.renderFrame(t); t += FRAME }
        scene.renderFrame(MARQUEE_EARLY - 3 * FRAME)
        scene.renderFrame(MARQUEE_EARLY - 2 * FRAME)
        scene.renderFrame(MARQUEE_EARLY - FRAME)
    }

    @Test fun everyTruncatedTvNameReadsInFullWhileFocused() {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scene = scene(surface, reduced = false)
            try {
                prepare(scene, surface)
                val early = shot(scene, MARQUEE_EARLY, "${surface.name}-tv-1920")
                val late = shot(scene, MARQUEE_LATE, "${surface.name}-tv-1920-scrolled")
                val nodes = texts(scene)
                if (nodes.isEmpty()) failures += "${surface.name}: rendered no text"
                for (node in nodes) {
                    val layout = node.layout()?.takeIf { it.layoutInput.maxLines == 1 } ?: continue
                    val name = "${surface.name}: \"${node.label().take(40)}\""
                    if (layout.ellipsized()) { failures += "$name ends in an ellipsis and never reads in full"; continue }
                    val clipped = layout.lineCount == 1 && node.boundsInRoot.width > 0f && layout.multiParagraph.intrinsics.maxIntrinsicWidth > node.boundsInRoot.width + 1f
                    if (clipped && !early.differs(late, node.boundsInRoot)) failures += "$name is cut off and does not scroll"
                }
                if (surface.name == "source-integrations-xtream") {
                    for (text in listOf("Default live", "XXX filtered")) {
                        val label = nodes.firstOrNull { it.label() == text }
                        val layout = label?.layout()
                        if (label == null || layout == null) failures += "${surface.name}: trailing $text label missing"
                        else if (layout.lineCount != 1) failures += "${surface.name}: trailing $text label wraps over ${layout.lineCount} lines"
                        else if (label.boundsInRoot.width + 1f < layout.multiParagraph.intrinsics.maxIntrinsicWidth)
                            failures += "${surface.name}: trailing $text label squeezed to ${label.boundsInRoot.width} wide"
                    }
                }
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test fun reducedMotionKeepsEveryNameStill() {
        val failures = mutableListOf<String>()
        for (surface in surfaces) {
            val scene = scene(surface, reduced = true)
            try {
                prepare(scene, surface)
                val early = shot(scene, MARQUEE_EARLY)
                val late = shot(scene, MARQUEE_LATE)
                for (node in texts(scene)) if (early.differs(late, node.boundsInRoot))
                    failures += "${surface.name}: \"${node.label().take(40)}\" moves under reduced motion"
            } finally { scene.close() }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private class CompleteRemoteEngine : VizioRemoteEngine {
        override suspend fun run(operation: String, input: JsonObject) =
            VizioControllerOutput(VizioControllerOutputKind.COMPLETE, null, null, null, null, false)
        override fun close() = Unit
    }

    private companion object {
        const val S = .5f
        const val FRAME = 16_666_667L
        const val MARQUEE_EARLY = 3_000_000_000L
        const val MARQUEE_LATE = 4_500_000_000L
    }
}
