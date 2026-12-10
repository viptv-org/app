package org.viptv.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

class FireTvDensityTest {
    @Test fun tvTestsRenderAtTheFireTvDensity() {
        val counts = File("src/desktopTest/kotlin").walkTopDown()
            .filter { it.isFile && it.name.startsWith("Tv") && it.extension == "kt" }
            .associate { it.nameWithoutExtension to DENSITY_ONE.findAll(it.readText()).count() }
        val grown = counts.filter { (name, count) -> count > (LEGACY[name] ?: 0) }
            .map { (name, count) -> "$name has $count, allowed ${LEGACY[name] ?: 0}" }
        assertTrue(grown.isEmpty(), "render TV tests with Surfaces.tv (1920x1080 at density 2, like the Fire TV), not Density(1f):\n" +
            grown.joinToString("\n"))
        val shrunk = LEGACY.filter { (name, allowed) -> (counts[name] ?: 0) < allowed }.keys
        assertTrue(shrunk.isEmpty(), "lower the allowance in LEGACY for $shrunk")
    }

    private companion object {
        val DENSITY_ONE = Regex("""Density\(1f""")
        val LEGACY = mapOf(
        "TvAccountDevicesFocusTest" to 1,
        "TvAccountRecoveryUiTest" to 4,
        "TvAddonFilterFocusTest" to 1,
        "TvAddonSettingsFocusTest" to 1,
        "TvBackdropGateVisualTest" to 2,
        "TvBusyFocusTest" to 1,
        "TvCalendarChipDownTest" to 2,
        "TvCardVisualTest" to 4,
        "TvCatalogEmptyTest" to 1,
        "TvChipRowDownTest" to 1,
        "TvConfirmDialogUiTest" to 2,
        "TvCrashNoticeFocusTest" to 1,
        "TvDetailsArtworkRetryTest" to 1,
        "TvDetailsFocusReturnTest" to 1,
        "TvDisplaySettingsTest" to 3,
        "TvDpadPassTest" to 1,
        "TvEntryAndSourcesUiTest" to 3,
        "TvEpisodeJumpTest" to 1,
        "TvEpisodeShelfTitleTest" to 1,
        "TvFilterBarTest" to 1,
        "TvGatewaySettingsFocusTest" to 1,
        "TvGuideChannelLabelTest" to 2,
        "TvGuideRowBoundsTest" to 1,
        "TvHeroParkTest" to 1,
        "TvHeroResumeBarTest" to 1,
        "TvHistoryCorrectionFocusTest" to 1,
        "TvHoldTest" to 1,
        "TvHomeUpNavigationTest" to 2,
        "TvLandingScrollSafetyTest" to 1,
        "TvLeadingFocusTest" to 2,
        "TvListRemovalFocusTest" to 1,
        "TvLiveFilterFocusTest" to 1,
        "TvLiveTextSizeTest" to 2,
        "TvLocalParentalSettingsTest" to 1,
        "TvMenuMetricsTest" to 1,
        "TvNavigationFocusTest" to 1,
        "TvParentalControlsFocusTest" to 3,
        "TvParentalDialogsTest" to 1,
        "TvPinScreenTest" to 1,
        "TvPlayerBufferSourceLineTest" to 1,
        "TvPlayerFailureUiTest" to 1,
        "TvPlayerFocusUiTest" to 1,
        "TvPreferenceRowsUiTest" to 1,
        "TvProfileDialogsTest" to 2,
        "TvProfileLockDialogTest" to 1,
        "TvRemoteSheetUiTest" to 2,
        "TvRowEndEdgeTest" to 1,
        "TvRowRightEdgeTest" to 1,
        "TvSearchEdgeUiTest" to 1,
        "TvSettingsChoiceDialogUiTest" to 1,
        "TvSettingsGroupsFocusTest" to 1,
        "TvSettingsVisualTest" to 1,
        "TvShelfFocusRegressionTest" to 2,
        "TvShelfRefreshFocusTest" to 1,
        "TvShelfScrollVisualTest" to 1,
        "TvTopBarUpFocusTest" to 1,
        "TvVodMatchesFocusTest" to 2,
        "TvXtreamConnectionsFocusTest" to 1,
        )
    }
}
