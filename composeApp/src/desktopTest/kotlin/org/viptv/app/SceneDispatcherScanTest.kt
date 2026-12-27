package org.viptv.app

import java.io.File
import kotlin.test.*

class SceneDispatcherScanTest {
    private val root = File("src/desktopTest/kotlin")

    @Test fun everySceneRunsItsCoroutinesOnTheSwingEventThread() {
        assertEquals(emptyList(), (scenes - awaitDriver.toSet()).sorted(),
            "a scene built on the default context resumes its timers on the timer thread beside the one that renders it: build it with uiScene and render frames with renderFrame(t), which run the scene's own coroutines on the event thread")
    }

    @Test fun everyClassOnTheListStillNeedsTheDriver() {
        assertEquals(emptyList(), awaitDriver.filter { it !in scenes }, "take the classes that moved off the list")
        assertEquals(awaitDriver.sorted(), awaitDriver.toList(), "keep the list sorted")
    }

    @Test fun theScanSeesEveryWayIntoAScene() {
        for ((way, code) in mapOf(
            "on the default context" to "val scene = ImageComposeScene(390, 844, Density(1f)) { Box {} }",
            "without a density" to "val scene = ImageComposeScene(width, height) { Box {} }",
            "on another dispatcher" to "val scene = ImageComposeScene(390, 844, Density(1f), coroutineContext = Dispatchers.IO) { Box {} }",
            "through a helper" to "private fun open() = ImageComposeScene(\n    1920, 1080,\n    Density(1f),\n) { Box {} }",
            "another scene's dispatcher" to "val scene = ImageComposeScene(390, 844, Density(1f), coroutineContext = other) { Box {} }",
        )) assertTrue(buildsUnconfinedScene(code), way)
        for ((way, code) in mapOf(
            "through the scene helper" to "val scene = uiScene(390, 844) { Box {} }",
            "with the scene dispatcher" to "val scene = ImageComposeScene(390, 844, Density(1f), coroutineContext = UiSceneDispatcher) { Box {} }",
            "in a comment" to "// ImageComposeScene(390, 844, Density(1f)) {}\nval scene = uiScene(390, 844) { Box {} }",
            "in a string" to "val name = \"ImageComposeScene(390, 844, Density(1f))\"",
        )) assertFalse(buildsUnconfinedScene(code), way)
    }

    private val scenes by lazy {
        assertTrue(root.isDirectory, "run from composeApp: ${File(".").absolutePath}")
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { buildsUnconfinedScene(it.readText()) }
            .map { it.nameWithoutExtension }.toSet()
    }

    private fun buildsUnconfinedScene(source: String): Boolean {
        val code = maskedSource(source)
        return sceneCall.findAll(code).any { call ->
            val open = call.range.last
            !dispatcher.containsMatchIn(code.substring(open, matching(code, open)))
        }
    }

    private fun matching(code: String, open: Int): Int {
        var depth = 0
        for (index in open until code.length) {
            if (code[index] == '(') depth++
            else if (code[index] == ')' && --depth == 0) return index
        }
        return code.length - 1
    }

    private val sceneCall = Regex("""\bImageComposeScene\s*\(""")
    private val dispatcher = Regex("""\bcoroutineContext\s*=\s*UiSceneDispatcher\b""")

    private companion object {
        val awaitDriver = listOf(
            "AboutUpdateLinesTest",
            "AboutVersionPageTest",
            "AboutVersionTest",
            "AccentChoiceTest",
            "AccountCapabilityTest",
            "AccountSecurityUiTest",
            "AddDeviceAccessTest",
            "AddProfileTilesUiTest",
            "AddonFailureNoticeTest",
            "AddonManySettingsTest",
            "AddonReconfigureTest",
            "AddonReorderUiTest",
            "AndroidPolishUiTest",
            "AnimeTabAvailabilityTest",
            "AudioSubtitlesPanelUiTest",
            "BackArrowsUiTest",
            "BackendBannerTvFocusTest",
            "BackendBannerTvPagesTest",
            "BestMatchesAppUiTest",
            "BottomBarSafeAreaUiTest",
            "BottomClearanceUiTest",
            "BrowseBackRestoreRenderTest",
            "BrowseGridAndSkeletonTest",
            "BrowseRequiredFilterTest",
            "BrowserDetailsBackdropTest",
            "BrowserFullscreenTest",
            "BrowserPictureInPictureTest",
            "BufferedTimelineUiTest",
            "CalendarClockUiTest",
            "CalendarControlsUiTest",
            "CalendarMonthNavigationUiTest",
            "CaptionTextUiTest",
            "CardMotionTest",
            "CastSourceSwitchUiTest",
            "CatalogEmptyStateTest",
            "CaughtUpNextEpisodeTest",
            "ChangePasswordTest",
            "ClampedTextOverflowTest",
            "ContinueWatchingPlayerEpisodesTest",
            "ContinueWatchingRemovalUiTest",
            "ContinueWatchingUiTest",
            "DesignCopyTest",
            "DesktopBackInputsTest",
            "DesktopDetailHeroUiTest",
            "DesktopFullscreenTest",
            "DesktopHeroHoverTest",
            "DesktopPlayerHoverControlsTest",
            "DesktopPlayerShortcutsTest",
            "DesktopShellHoverTest",
            "DesktopTitleBarDragTest",
            "DesktopVizioWiringUiTest",
            "DetailHeroRestartLayoutsTest",
            "DetailTitleFitTest",
            "DetailsHeroResumeTest",
            "DetailsHeroStabilityTest",
            "DetailsHeroUnifiedTest",
            "DetailsInstantShellTest",
            "DetailsNoRedundantRefreshTest",
            "DetailsPerTitleStateTest",
            "DetailsPinnedHeaderUiTest",
            "DetailsPlayResumeTest",
            "DeviceApprovalPageTest",
            "DevicePairingDenialUiTest",
            "DiscoverFilterBarTest",
            "DownloadsUiTest",
            "DrawerKeyboardTest",
            "DynamicCatalogTypesTest",
            "EpisodeFillerUiTest",
            "EpisodeWatchedStateUiTest",
            "ErrorSlateNoticeUiTest",
            "ExternalScreenPickerUiTest",
            "FilterBarPagesTest",
            "FrameDelayTest",
            "GatewaySettingsUiTest",
            "GroupedSearchUiTest",
            "HeroFailedArtworkTest",
            "HeroLogoTransitionTest",
            "HeroMotionTest",
            "HoldGestureTest",
            "HomeGenresAppUiTest",
            "HomePageStatesUiTest",
            "IdlePlayerCloseTest",
            "IdleRenderTest",
            "ImageFallbackSitesTest",
            "ImageLoaderSingletonTest",
            "InstantPlayerStartupUiTest",
            "LandscapePosterFallbackTest",
            "LandscapeRailUiTest",
            "LibraryContinueArtworkTest",
            "ListRemovalUiTest",
            "LiveEmptyArtworkTest",
            "LiveGuideLiveBlockTest",
            "LiveGuideSliverCellsTest",
            "LiveOrganizeTest",
            "LivePlayerBannerUiTest",
            "LivePlayerChromeUiTest",
            "LiveRecoveryUiTest",
            "LiveSourceBackdropTest",
            "LiveUiTest",
            "ManageProfilesPinTest",
            "MemberHouseholdPinTest",
            "MergedCalendarAppUiTest",
            "MissingArtTileUiTest",
            "MyListFailureSurfacesUiTest",
            "MyListSeeAllTest",
            "MyListSegmentsUiTest",
            "NativeFocusLayerTest",
            "NextEpisodeEndPanelUiTest",
            "NoticeToastTest",
            "NoticeToastTvFocusTest",
            "OfflineArtworkTest",
            "OfflinePageStateTest",
            "OfflineProfilePickerTest",
            "PageBackControlTest",
            "ParentControlsUiTest",
            "PendingPlaybackUiTest",
            "PhonePlayerActionsUiTest",
            "PhoneSheetNavBarTest",
            "PhoneSourceSummaryTest",
            "PhoneSystemBarsUiTest",
            "PhoneTransportCentreUiTest",
            "PlaybackResumeUnificationTest",
            "PlayerControlBaselinesUiTest",
            "PlayerControlFailureTest",
            "PlayerControlsIdleHideUiTest",
            "PlayerControlsMotionTest",
            "PlayerEpisodePickerUiTest",
            "PlayerFailurePageTest",
            "PlayerOfflineNoticeUiTest",
            "PlayerOpeningIndicatorUiTest",
            "PlayerSettingsLinkUiTest",
            "PlayerStatePerPlaybackUiTest",
            "PointerAffordanceTest",
            "PointerFocusVisibilityTest",
            "PointerHoldStreamTest",
            "ProfileHomeSkeletonTest",
            "ProfileMenuUiTest",
            "ProfilePageRetryTest",
            "PullToRefreshUiTest",
            "ScrollEdgeFadeUiTest",
            "SearchPhoneNavTest",
            "SearchPlaceholderUiTest",
            "SearchableSelectTest",
            "SecureWindowTest",
            "SettingsBackTest",
            "SettingsGroupsLayoutTest",
            "SettingsPaneStyleTest",
            "SettingsRailLayoutTest",
            "SheetDragDismissTest",
            "SkipSegmentsUiTest",
            "SourceIntegrationFormUiTest",
            "SourceIntegrationsUiTest",
            "SourceOpenFailureTest",
            "SourceRowAddonTextUiTest",
            "SourceRowBoundsUiTest",
            "SourceRowMenuTest",
            "SourceRowSolidParityUiTest",
            "StartupRetryTvFocusTest",
            "StartupShellUiTest",
            "StartupSurfaceUiTest",
            "StremioImportRealFixtureTest",
            "StremioImportUiTest",
            "SurfaceMatrix",
            "SystemPictureInPictureUiTest",
            "SystemSearchFocusUiTest",
            "TextOverArtworkContrastTest",
            "TimelineSegmentsUiTest",
            "TitleLogoReadabilityTest",
            "TitleMenuUiTest",
            "TitlePageViewer",
            "TvAccountDevicesFocusTest",
            "TvAccountRecoveryUiTest",
            "TvBackdropGateVisualTest",
            "TvBusyFocusTest",
            "TvCatalogEmptyTest",
            "TvConfirmDialogUiTest",
            "TvDetailsArtworkRetryTest",
            "TvDpadPassTest",
            "TvEpisodeShelfTitleTest",
            "TvFilterBarTest",
            "TvFocusRingShapeTest",
            "TvGatewaySettingsFocusTest",
            "TvHeroParkTest",
            "TvHistoryCorrectionFocusTest",
            "TvHoldTest",
            "TvLeadingFocusTest",
            "TvListRemovalFocusTest",
            "TvLiveFilterFocusTest",
            "TvLocalParentalSettingsTest",
            "TvLongNamesUiTest",
            "TvMenuMetricsTest",
            "TvParentalControlsFocusTest",
            "TvParentalDialogsTest",
            "TvPlayerFocusUiTest",
            "TvPreferenceRowsUiTest",
            "TvProfileLockDialogTest",
            "TvRemoteSheetUiTest",
            "TvRowEndEdgeTest",
            "TvRowRightEdgeTest",
            "TvSearchEdgeUiTest",
            "TvSettingsChoiceDialogUiTest",
            "TvSettingsGroupsFocusTest",
            "TvSettingsVisualTest",
            "TvTopBarFontScaleTest",
            "TvXtreamConnectionsFocusTest",
            "UiThreadConfinementTest",
            "WatchOnTvSetupUiTest",
        )
    }
}
