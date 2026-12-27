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
            "AndroidPolishUiTest",
            "AnimeTabAvailabilityTest",
            "BackArrowsUiTest",
            "BackendBannerTvFocusTest",
            "BackendBannerTvPagesTest",
            "BestMatchesAppUiTest",
            "BottomClearanceUiTest",
            "BrowseBackRestoreRenderTest",
            "BrowseGridAndSkeletonTest",
            "BrowserDetailsBackdropTest",
            "BrowserFullscreenTest",
            "BrowserPictureInPictureTest",
            "BufferedTimelineUiTest",
            "CalendarClockUiTest",
            "CalendarControlsUiTest",
            "CaptionTextUiTest",
            "CardMotionTest",
            "CastSourceSwitchUiTest",
            "CaughtUpNextEpisodeTest",
            "ChangePasswordTest",
            "ClampedTextOverflowTest",
            "ContinueWatchingPlayerEpisodesTest",
            "ContinueWatchingRemovalUiTest",
            "ContinueWatchingUiTest",
            "DesktopBackInputsTest",
            "DesktopHeroHoverTest",
            "DesktopPlayerHoverControlsTest",
            "DesktopPlayerShortcutsTest",
            "DesktopShellHoverTest",
            "DesktopVizioWiringUiTest",
            "DetailTitleFitTest",
            "DetailsHeroStabilityTest",
            "DetailsHeroUnifiedTest",
            "DetailsInstantShellTest",
            "DetailsNoRedundantRefreshTest",
            "DetailsPlayResumeTest",
            "DevicePairingDenialUiTest",
            "DynamicCatalogTypesTest",
            "EpisodeFillerUiTest",
            "EpisodeWatchedStateUiTest",
            "ErrorSlateNoticeUiTest",
            "ExternalScreenPickerUiTest",
            "FrameDelayTest",
            "GatewaySettingsUiTest",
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
            "LandscapeRailUiTest",
            "LibraryContinueArtworkTest",
            "ListRemovalUiTest",
            "LiveEmptyArtworkTest",
            "LiveGuideLiveBlockTest",
            "LiveGuideSliverCellsTest",
            "LiveOrganizeTest",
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
            "PendingPlaybackUiTest",
            "PhoneSheetNavBarTest",
            "PhoneSystemBarsUiTest",
            "PhoneTransportCentreUiTest",
            "PlaybackResumeUnificationTest",
            "PlayerControlBaselinesUiTest",
            "PlayerControlFailureTest",
            "PlayerControlsIdleHideUiTest",
            "PlayerControlsMotionTest",
            "PlayerFailurePageTest",
            "PlayerOfflineNoticeUiTest",
            "PlayerOpeningIndicatorUiTest",
            "PlayerSettingsLinkUiTest",
            "PlayerStatePerPlaybackUiTest",
            "PointerHoldStreamTest",
            "ProfileHomeSkeletonTest",
            "ProfilePageRetryTest",
            "PullToRefreshUiTest",
            "SearchPhoneNavTest",
            "SearchPlaceholderUiTest",
            "SettingsBackTest",
            "SettingsPaneStyleTest",
            "SettingsRailLayoutTest",
            "SheetDragDismissTest",
            "SourceRowAddonTextUiTest",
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
            "TitlePageViewer",
            "TvAccountDevicesFocusTest",
            "TvAccountRecoveryUiTest",
            "TvBackdropGateVisualTest",
            "TvCatalogEmptyTest",
            "TvConfirmDialogUiTest",
            "TvDetailsArtworkRetryTest",
            "TvEpisodeShelfTitleTest",
            "TvFocusRingShapeTest",
            "TvGatewaySettingsFocusTest",
            "TvHeroParkTest",
            "TvHistoryCorrectionFocusTest",
            "TvLeadingFocusTest",
            "TvListRemovalFocusTest",
            "TvLiveFilterFocusTest",
            "TvLocalParentalSettingsTest",
            "TvLongNamesUiTest",
            "TvParentalDialogsTest",
            "TvPreferenceRowsUiTest",
            "TvRowEndEdgeTest",
            "TvRowRightEdgeTest",
            "TvSearchEdgeUiTest",
            "TvSettingsChoiceDialogUiTest",
            "TvSettingsGroupsFocusTest",
            "TvSettingsVisualTest",
            "TvTopBarFontScaleTest",
            "TvXtreamConnectionsFocusTest",
            "UiThreadConfinementTest",
        )
    }
}
