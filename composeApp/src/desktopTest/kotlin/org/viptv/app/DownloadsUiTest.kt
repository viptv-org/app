package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Rule
import org.viptv.app.FakeDownloads.Companion.GIB
import org.viptv.app.FakeDownloads.Companion.NOW
import org.viptv.app.FakeDownloads.Companion.episode
import org.viptv.app.FakeDownloads.Companion.item
import org.viptv.app.downloads.DownloadOverview
import org.viptv.app.downloads.DownloadShare
import org.viptv.app.downloads.DownloadState
import org.viptv.app.downloads.DownloadTrack
import org.viptv.app.downloads.ProfileDownloads
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation
import org.viptv.app.features.details.DetailEpisodeCard
import org.viptv.app.features.downloads.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DownloadsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    @Test fun tappingAnEpisodeControlShowsItQueuedInTheSameFrame() {
        val fake = FakeDownloads()
        val card = episode(1, 3)
        val scene = scene(fake.actions(clock = System::currentTimeMillis)) { DetailEpisodeCard(card, true, {}, download = true) }
        try {
            frames(scene)
            click(described(scene, "Download S1 E3"))
            scene.renderFrame(20 * 16_666_667L)
            assertNotNull(nodes(scene).firstOrNull { description(it) == "Downloading 0%" }, "The control shows Queued in the frame of the tap")
            assertEquals(listOf("title:tt-series:3"), fake.calls)
            fake.items.value = listOf(item(card, DownloadState.Downloading, done = GIB))
            scene.renderUntil(what = "the progress ring") { nodes(scene).any { description(it) == "Downloading 50%" } }
            fake.items.value = listOf(item(card, DownloadState.Completed, done = 2 * GIB))
            scene.renderUntil(what = "the downloaded check") { nodes(scene).any { description(it) == "Downloaded" } }
        } finally { scene.close() }
    }

    @Test fun aPlatformWithoutDownloadsDrawsNoControl() {
        val scene = uiScene(400, 300) { ViptvTheme { DetailEpisodeCard(episode(1, 3), true, {}, download = true) } }
        try {
            frames(scene)
            assertTrue(nodes(scene).none { description(it).startsWith("Download") })
        } finally { scene.close() }
    }

    @Test fun downloadsPageShowsEvictionStorageLimitAndKeepsKeptItemsOnDeleteWatched() {
        val expiring = item(episode(1, 1), DownloadState.Completed, done = 2 * GIB, watchedAt = NOW - 3_600_000L, expiresAt = NOW + 23 * 3_600_000L)
        val kept = item(episode(1, 2), DownloadState.Completed, done = 2 * GIB, watchedAt = NOW - 3_600_000L, keep = true)
        val waiting = item(episode(1, 3), DownloadState.WaitingForSpace, done = GIB / 2)
        val fake = FakeDownloads(listOf(expiring, kept, waiting), evicted = 2)
        val actions = fake.actions()
        val scene = scene(actions, height = 1200) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            val shown = texts(scene)
            assertTrue("Removed 2 old downloads to make space" in shown, "$shown")
            assertTrue(STORAGE_LIMIT_REACHED in shown && "Raise limit" in shown && "Manage" in shown)
            assertTrue(shown.any { it.contains("Watched · deletes in 23 h") } && shown.any { it.contains("Watched · kept") }, "$shown")
            assertEquals(1, shown.count { it == "Keep" }, "Only the expiring watched row offers Keep")
            click(clickable(scene, "Delete watched"))
            frames(scene)
            assertEquals(listOf("delete:${expiring.id}", "notice:Deleted 1 watched download"), fake.calls)
            click(described(scene, "Dismiss"))
            assertEquals(0, fake.evictionNotice.value)
            click(clickable(scene, "Raise limit"))
            frames(scene)
            click(clickable(scene, "25 GB"))
            assertEquals(25L * GIB, fake.settings.value.storageLimitBytes)
        } finally { scene.close() }
    }

    @Test fun emptyPageOffersBrowseOnlyWhileOnline() {
        val actions = FakeDownloads().actions()
        val online = scene(actions) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = true) }
        try {
            frames(online)
            val shown = texts(online)
            assertTrue(DOWNLOADS_EMPTY_TITLE in shown && "Browse" in shown)
            assertFalse(org.viptv.app.state.OFFLINE_NO_NETWORK in shown)
        } finally { online.close() }
        val away = scene(actions) { DownloadsScreen(actions, offline = true, browse = {}, showTitle = true) }
        try {
            frames(away)
            val shown = texts(away)
            assertTrue(org.viptv.app.state.OFFLINE_NO_NETWORK in shown, "offline page shows its offline line: $shown")
            assertFalse("Browse" in shown)
        } finally { away.close() }
    }

    @Test fun offlinePageShowsOfflineLineAndDisablesNetworkActionsWithReason() {
        val done = item(episode(1, 1), DownloadState.Completed, done = 2 * GIB)
        val paused = item(episode(1, 2), DownloadState.Paused, done = GIB)
        val failed = item(episode(1, 3), DownloadState.Failed, failure = "The source stopped working.")
        val fake = FakeDownloads(listOf(done, paused, failed))
        val actions = fake.actions()

        val scene = scene(actions, width = 390, height = 960) { DownloadsScreen(actions, offline = true, browse = {}, showTitle = false) }
        try {
            frames(scene)
            val shown = texts(scene)
            assertTrue(org.viptv.app.state.OFFLINE_NO_NETWORK in shown, "phone offline page shows offline line without showTitle: $shown")
            assertTrue(OFFLINE_ACTION_REASON in shown, "disabled Try again explains why: $shown")

            val tryAgain = button(scene, "Try again")
            assertTrue(tryAgain.config.contains(SemanticsProperties.Disabled), "Try again must be disabled offline")
            assertEquals(OFFLINE_ACTION_REASON, tryAgain.config.getOrNull(SemanticsProperties.StateDescription))
            assertFalse(button(scene, "Remove").config.contains(SemanticsProperties.Disabled), "Remove stays enabled offline")

            click(described(scene, "Download S1 E3"))
            frames(scene)
            assertTrue(fake.calls.isEmpty(), "tapping a failed control offline opens its menu instead of retrying")
            val menuTryAgain = menuRow(scene, "Try again")
            assertTrue(menuTryAgain.config.contains(SemanticsProperties.Disabled))
            assertTrue(text(menuTryAgain).contains(OFFLINE_ACTION_REASON), text(menuTryAgain))
            val menuChange = menuRow(scene, CHANGE_SOURCE)
            assertTrue(menuChange.config.contains(SemanticsProperties.Disabled))
            assertTrue(text(menuChange).contains(OFFLINE_ACTION_REASON), text(menuChange))
        } finally { scene.close() }

        val pausedScene = scene(actions, width = 390, height = 960) { DownloadsScreen(actions, offline = true, browse = {}, showTitle = true) }
        try {
            frames(pausedScene)
            assertTrue(org.viptv.app.state.OFFLINE_NO_NETWORK in texts(pausedScene))
            click(described(pausedScene, "Downloading 50%"))
            frames(pausedScene)
            val resume = menuRow(pausedScene, "Resume")
            assertTrue(resume.config.contains(SemanticsProperties.Disabled), "Resume must be disabled offline")
            assertTrue(text(resume).contains(OFFLINE_ACTION_REASON), text(resume))
            val cancel = menuRow(pausedScene, "Cancel download")
            assertFalse(cancel.config.contains(SemanticsProperties.Disabled), "Cancel stays enabled offline")
        } finally { pausedScene.close() }

        val detailsScene = scene(actions, width = 390, height = 960) { DownloadsScreen(actions, offline = true, browse = {}, showTitle = false) }
        try {
            frames(detailsScene)
            click(clickable(detailsScene) { it.contains("S1 E1") })
            frames(detailsScene)
            assertFalse(button(detailsScene, "Play").config.contains(SemanticsProperties.Disabled), "Play stays enabled offline")
            val change = button(detailsScene, CHANGE_SOURCE)
            assertTrue(change.config.contains(SemanticsProperties.Disabled), "Change source must be disabled offline")
            assertEquals(OFFLINE_ACTION_REASON, change.config.getOrNull(SemanticsProperties.StateDescription))
            assertTrue(CHANGE_SOURCE_OFFLINE_REASON in texts(detailsScene), "${texts(detailsScene)}")
        } finally { detailsScene.close() }

        fake.calls.clear()
        val onlineScene = scene(actions, width = 390, height = 960) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = true) }
        try {
            frames(onlineScene)
            assertFalse(org.viptv.app.state.OFFLINE_NO_NETWORK in texts(onlineScene))
            assertFalse(button(onlineScene, "Try again").config.contains(SemanticsProperties.Disabled))
            click(clickable(onlineScene, "Try again"))
            assertEquals(listOf("resume:${failed.id}"), fake.calls)
            click(described(onlineScene, "Downloading 50%"))
            frames(onlineScene)
            val resume = menuRow(onlineScene, "Resume")
            assertFalse(resume.config.contains(SemanticsProperties.Disabled))
            click(resume)
            assertEquals("resume:${paused.id}", fake.calls.last())
        } finally { onlineScene.close() }
    }

    @Test fun settingsChangeTheDeviceDownloadSettings() {
        val fake = FakeDownloads()
        val scene = scene(fake.actions(), height = 800) { DownloadSettingsPage(fake, compact = true) }
        try {
            frames(scene)
            assertTrue(texts(scene).any { it.contains("Storage limit") && it.contains("50 GB") })
            assertTrue(texts(scene).any { it.contains("Delete watched downloads") && it.contains("After 1 day") })
            click(clickable(scene) { it.contains("Delete watched downloads") })
            frames(scene)
            click(clickable(scene, "After 1 week"))
            assertEquals(7 * 86_400_000L, fake.settings.value.deleteWatchedAfterMillis)
            click(clickable(scene) { it.contains("Download on Wi‑Fi only") })
            assertFalse(fake.settings.value.wifiOnly)
        } finally { scene.close() }
    }

    @Test fun rowShowsItsSourceAndOpensDetailsWithTracksAndChangeSource() {
        val saved = item(episode(1, 3), DownloadState.Completed, done = 2 * GIB).copy(sourceProvider = "Torrentio",
            sourceLabel = "Torrentio\n1080p", sourceDetail = "Severance.S01E03.1080p.WEB-DL.DDP5.1.H.264-NTb\n💾 2.1 GB", format = "mkv",
            tracks = listOf(DownloadTrack("audio", "eng", "English 5.1", embedded = true),
                DownloadTrack("subtitle", "eng", null, embedded = true), DownloadTrack("subtitle", "spa", null, embedded = false)))
        val fake = FakeDownloads(listOf(saved))
        val actions = fake.actions()
        val scene = scene(actions, height = 900) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            assertTrue(texts(scene).any { it.contains("Torrentio · 1080p · 2 GB") }, "${texts(scene)}")
            click(clickable(scene) { it.contains("S1 E3") })
            frames(scene)
            val shown = texts(scene)
            listOf(DOWNLOAD_DETAILS_TITLE, "Torrentio\n1080p", "Severance.S01E03.1080p.WEB-DL.DDP5.1.H.264-NTb\n💾 2.1 GB", "MKV",
                "Audio", "English · English 5.1", "Subtitles", "English", "Spanish", "Embedded", "Add-on").forEach {
                assertTrue(shown.any { line -> line.contains(it) }, "details must show '$it': $shown")
            }
            click(clickable(scene, CHANGE_SOURCE))
            frames(scene)
            assertEquals(listOf("opened:${saved.id}", "change:${saved.id}"), fake.calls, "opening the sheet asks for a track probe")
            assertFalse(DOWNLOAD_DETAILS_TITLE in texts(scene), "Change source closes the sheet")
        } finally { scene.close() }
    }

    @Test fun aFailedSwitchKeepsTheOldFileAndSaysWhyWhileTracksAreChecked() {
        val kept = item(episode(1, 3), DownloadState.Completed, done = 2 * GIB, failure = "Couldn't switch source: The source stopped working.")
            .copy(sourceProvider = "Torrentio")
        val fake = FakeDownloads(listOf(kept))
        val actions = fake.actions()
        val scene = scene(actions, height = 900) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            assertTrue(texts(scene).any { it.contains("Couldn't switch source: The source stopped working.") }, "${texts(scene)}")
            click(clickable(scene) { it.contains("S1 E3") })
            frames(scene)
            val shown = texts(scene)
            assertEquals(2, shown.count { it == "Checking tracks…" }, "$shown")
            assertTrue(shown.none { it.startsWith("No ") }, "$shown")
            assertTrue("Play" in shown, "the old file still plays: $shown")
        } finally { scene.close() }
    }

    @Test fun aCutDownloadShowsWhereItEndsAndIsFetchedAgainFromItsMenuAndDetails() {
        val cut = item(episode(1, 3), DownloadState.Completed, done = 2 * GIB, endsAt = 1_510_000).copy(sourceProvider = "Example")
        val fake = FakeDownloads(listOf(cut))
        val actions = fake.actions()
        val scene = scene(actions, height = 900) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            assertTrue(texts(scene).any { it.contains("Incomplete · ends at 25:10") }, "${texts(scene)}")
            click(described(scene, "Download incomplete"))
            frames(scene)
            val menu = texts(scene)
            assertTrue(menu.indexOf(DOWNLOAD_AGAIN) in 0 until menu.indexOf("Play"), "$menu")
            assertTrue(CHANGE_SOURCE in menu, "$menu")
            click(menuRow(scene, DOWNLOAD_AGAIN))
            frames(scene)
            click(clickable(scene) { it.contains("S1 E3") })
            frames(scene)
            assertEquals(2, texts(scene).count { it.contains("Incomplete · ends at 25:10") }, "${texts(scene)}")
            click(button(scene, DOWNLOAD_AGAIN))
            assertEquals(listOf("again:${cut.id}", "opened:${cut.id}", "again:${cut.id}"), fake.calls.snapshot())
        } finally { scene.close() }
    }

    @Test fun aCutDownloadsLinesAreWholeAtEveryTextSize() {
        val lines = listOf("Incomplete · ends at 1:48:00", "Couldn't download again: The source stopped working.")
        val cut = item(FakeDownloads.movie(), DownloadState.Completed, done = 2 * GIB, endsAt = 6_480_000, failure = lines[1])
        for (textSize in listOf(1f, 1.3f, 2f)) for (offline in listOf(false, true)) {
            val actions = FakeDownloads(listOf(cut)).actions()
            val scene = scene(actions, width = 390, height = 1600, textSize = textSize) { DownloadsScreen(actions, offline, browse = {}, showTitle = false) }
            try {
                frames(scene)
                assertWhole(scene, lines, "row at text $textSize")
                click(clickable(scene) { it.contains("Arrival") })
                frames(scene)
                assertWhole(scene, lines + DOWNLOAD_AGAIN, "details at text $textSize")
            } finally { scene.close() }
        }
    }

    @Test fun aFailedDownloadsReasonIsWholeAtEveryTextSize() {
        val reason = "No source for this title can be downloaded to this device."
        val actions = FakeDownloads(listOf(item(FakeDownloads.movie(), DownloadState.Failed, failure = reason))).actions()
        for (textSize in listOf(1f, 1.3f, 2f)) {
            val scene = scene(actions, width = 390, height = 1600, textSize = textSize) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
            try {
                frames(scene)
                assertWhole(scene, listOf("Couldn't download", reason), "row at text $textSize")
            } finally { scene.close() }
        }
    }

    @Test fun offlineACutDownloadPlaysButIsNotFetchedAgain() {
        val cut = item(episode(1, 3), DownloadState.Completed, done = 2 * GIB, endsAt = 1_510_000)
        val fake = FakeDownloads(listOf(cut))
        val actions = fake.actions()
        val scene = scene(actions, height = 900) { DownloadsScreen(actions, offline = true, browse = {}, showTitle = false) }
        try {
            frames(scene)
            click(described(scene, "Download incomplete"))
            frames(scene)
            val again = menuRow(scene, DOWNLOAD_AGAIN)
            assertTrue(again.config.contains(SemanticsProperties.Disabled))
            assertTrue(text(again).contains(OFFLINE_ACTION_REASON), text(again))
            click(menuRow(scene, "Play"))
            assertEquals(listOf("play:${cut.id}"), fake.calls.snapshot())
        } finally { scene.close() }
    }

    @Test fun episodeControlOffersChooseSourceBeforeAndChangeSourceAfter() {
        val fake = FakeDownloads()
        val card = episode(1, 3)
        val scene = scene(fake.actions()) { DetailEpisodeCard(card, true, {}, download = true) }
        try {
            frames(scene)
            customAction(described(scene, "Download S1 E3"), CHOOSE_SOURCE)
            assertEquals(listOf("choose:tt-series:3"), fake.calls)
            fake.items.value = listOf(item(card, DownloadState.Completed, done = 2 * GIB))
            scene.renderUntil(what = "the downloaded check") { nodes(scene).any { description(it) == "Downloaded" } }
            customAction(described(scene, "Downloaded"), CHANGE_SOURCE)
            assertEquals("change:${fake.items.value.single().id}", fake.calls.last())
        } finally { scene.close() }
    }

    @Test fun downloadSubtitlesSettingToggles() {
        val fake = FakeDownloads()
        val scene = scene(fake.actions(), height = 900) { DownloadSettingsPage(fake, compact = true) }
        try {
            frames(scene)
            assertTrue(fake.settings.value.downloadSubtitles)
            click(clickable(scene) { it.contains(DOWNLOAD_SUBTITLES) })
            assertFalse(fake.settings.value.downloadSubtitles)
        } finally { scene.close() }
    }

    @Test fun seriesChooseSourcePicksTheNextUnwatchedEpisodeThenOffersMoreFromThatRelease() {
        val fake = FakeDownloads()
        val actions = fake.actions()
        val series = Card(MediaIdentity("tt-series", "series", emptyList()), provider_id = "addon:cinemeta", title = "Severance", badges = emptyList())
        val episodes = listOf(episode(1, 1, progress = 1.0), episode(1, 2), episode(1, 3), episode(1, 4))
        val release = SourceCandidate("s1", "addon:torrentio", "Torrentio 1080p", quality_height = 1080,
            presentation = SourcePresentation(provider_name = "Torrentio"))
        val scene = scene(actions, height = 800) {
            TitleDownloadAction(series, episodes, 1L, TitleDownloadStyle.Tablet)
            actions.releasePrompt?.let { ReleaseFollowUpSheet(it, actions) }
        }
        try {
            frames(scene)
            click(clickable(scene, "Download"))
            frames(scene)
            click(clickable(scene, CHOOSE_SOURCE))
            frames(scene)
            assertEquals(listOf("choose:tt-series:2"), fake.calls, "the picker opens for the next unwatched episode")
            actions.sourcePicked(release)
            frames(scene)
            assertTrue(RELEASE_PROMPT_TITLE in texts(scene) && "Torrentio · 1080p" in texts(scene), "${texts(scene)}")
            listOf("Next 3", "Next 5", "Next 10", REST_OF_SEASON, NOT_NOW).forEach { clickable(scene, it) }
            click(clickable(scene, "Next 5"))
            frames(scene)
            assertEquals("next:5:s1", fake.calls.last())
            assertFalse(RELEASE_PROMPT_TITLE in texts(scene))
            actions.chooseSeriesSource(series, episodes[1], SeriesDownloadPlan(episodes, emptyMap(), NOW))
            actions.sourcePicked(release)
            frames(scene)
            click(clickable(scene, REST_OF_SEASON))
            assertEquals("season:1:s1", fake.calls.last())
            actions.chooseSeriesSource(series, episodes[1], SeriesDownloadPlan(episodes, emptyMap(), NOW))
            actions.pickerClosed()
            actions.sourcePicked(release)
            frames(scene)
            assertFalse(RELEASE_PROMPT_TITLE in texts(scene), "a pick for a single title asks nothing")
        } finally { scene.close() }
    }

    private val others = listOf(
        ProfileDownloads("p2", "Mika", listOf(other("p2", FakeDownloads.movie("tt-kite", "Kite Club")), other("p2", FakeDownloads.movie("tt-lantern", "Lantern Road")))),
        ProfileDownloads("p3", null, listOf(other("p3", FakeDownloads.movie("tt-orchard", "Orchard Street")))))

    private fun other(profile: String, card: Card) = item(card, DownloadState.Completed, done = 2 * GIB).copy(id = "$profile:${card.identity.id}", profileId = profile)

    @Test fun anAdultSeesOtherProfilesDownloadsByNameAndCanOnlyDeleteThem() {
        val own = item(FakeDownloads.movie(), DownloadState.Completed, done = 2 * GIB)
        val fake = FakeDownloads(listOf(own), overview = DownloadOverview(others, DownloadShare(4, 8L * GIB)))
        for (width in listOf(390, 800, 1280)) {
            val actions = fake.actions()
            val scene = scene(actions, width = width, height = 1400) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
            try {
                frames(scene)
                val shown = texts(scene)
                val order = listOf("Arrival", "Mika", "Kite Club", "Lantern Road", ANOTHER_PROFILE, "Orchard Street")
                assertEquals(order, shown.mapNotNull { text -> order.firstOrNull(text::startsWith) }, "$width")
                assertTrue("2 downloads · 4 GB" in shown, "$shown")
                assertEquals(1, nodes(scene).count { description(it) == "Downloaded" }, "only the profile's own download has the control that plays it")
                assertTrue(nodes(scene).none { text(it).contains("Kite Club") && it.config.contains(SemanticsActions.OnClick) }, "another profile's row opens nothing")
            } finally { scene.close() }
        }
        val actions = fake.actions()
        val scene = scene(actions, height = 1400) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            click(described(scene, "Delete Kite Club"))
            frames(scene)
            click(clickable(scene, "Delete"))
            scene.renderFrame(20 * 16_666_667L)
            assertFalse("Kite Club" in texts(scene), "the row leaves in the frame of the confirming tap")
            assertEquals(listOf("delete:p2:tt-kite"), fake.calls)
        } finally { scene.close() }
    }

    @Test fun anotherProfilesDownloadIsDeletedOnlyAfterAConfirmationThatNamesIt() {
        val fake = FakeDownloads(overview = DownloadOverview(others + ProfileDownloads("p4", "Robin", listOf(series("p4", 1), series("p4", 2)))))
        val actions = fake.actions()
        val scene = scene(actions, height = 1600) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            for ((control, title, body) in listOf(
                Triple("Delete Kite Club", "Delete Kite Club?", "This deletes it from Mika's downloads and frees 2 GB on this device."),
                Triple("Delete Orchard Street", "Delete Orchard Street?", "This deletes it from another profile's downloads and frees 2 GB on this device."),
                Triple("Delete S1 E2 · Episode 2", "Delete Harbour Nights · S1 E2 · Episode 2?", "This deletes it from Robin's downloads and frees 2 GB on this device."))) {
                click(described(scene, control))
                frames(scene)
                assertTrue(title in texts(scene) && body in texts(scene), "${texts(scene)}")
                click(clickable(scene, "Cancel"))
                frames(scene)
                assertFalse(title in texts(scene))
                described(scene, control)
            }
            assertTrue(fake.calls.isEmpty())
        } finally { scene.close() }
    }

    @Test fun aSeriesIsDeletedOnlyAfterAConfirmationWithTheCountAndSize() {
        val own = (1L..3L).map { series("p1", it) }
        val mikas = (1L..2L).map { series("p2", it, "Lantern Road") }
        val unnamed = listOf(series("p3", 1, "Orchard Street"))
        val fake = FakeDownloads(own, overview = DownloadOverview(listOf(ProfileDownloads("p2", "Mika", mikas), ProfileDownloads("p3", null, unnamed))))
        val actions = fake.actions()
        val scene = scene(actions, height = 2000) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            for ((name, body, items) in listOf(
                Triple("Harbour Nights", "This deletes 3 downloads and frees 6 GB on this device.", own),
                Triple("Lantern Road", "This deletes 2 of Mika's downloads and frees 4 GB on this device.", mikas),
                Triple("Orchard Street", "This deletes 1 of another profile's downloads and frees 2 GB on this device.", unnamed))) {
                fake.calls.clear()
                click(described(scene, "Delete $name"))
                frames(scene)
                assertTrue("Delete $name?" in texts(scene) && body in texts(scene), "${texts(scene)}")
                click(clickable(scene, "Cancel"))
                frames(scene)
                assertTrue(fake.calls.isEmpty() && name in texts(scene), "${texts(scene)}")
                click(described(scene, "Delete $name"))
                frames(scene)
                click(clickable(scene, "Delete"))
                scene.renderFrame(20 * 16_666_667L)
                assertFalse(name in texts(scene), "the series leaves in the frame of the confirming tap")
                assertEquals(items.map { "delete:${it.id}" }, fake.calls)
                frames(scene)
            }
        } finally { scene.close() }
    }

    private fun series(profile: String, number: Long, title: String = "Harbour Nights") =
        item(episode(1, number, series = title), DownloadState.Completed, done = 2 * GIB, seriesTitle = title).copy(id = "$profile:$title:$number", profileId = profile)

    @Test fun deleteAllAsksFirstWithTheCountAndSize() {
        val own = item(FakeDownloads.movie(), DownloadState.Completed, done = 2 * GIB)
        val fake = FakeDownloads(listOf(own), overview = DownloadOverview(others, DownloadShare(4, 8L * GIB)))
        val actions = fake.actions()
        val scene = scene(actions, height = 1400) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            click(clickable(scene, DELETE_ALL))
            frames(scene)
            assertTrue(DELETE_ALL_TITLE in texts(scene) && "This deletes 4 downloads from all profiles and frees 8 GB on this device." in texts(scene), "${texts(scene)}")
            click(clickable(scene, "Cancel"))
            frames(scene)
            assertTrue(fake.calls.isEmpty())
            assertFalse(DELETE_ALL_TITLE in texts(scene))

            click(clickable(scene, DELETE_ALL))
            frames(scene)
            click(clickable(scene, "Delete"))
            frames(scene)
            assertEquals(listOf("deleteAll"), fake.calls)
            assertTrue(DOWNLOADS_EMPTY_TITLE in texts(scene) && "Mika" !in texts(scene), "${texts(scene)}")
        } finally { scene.close() }
    }

    @Test fun anotherServersDownloadsAreOneLineWithoutTitles() {
        val fake = FakeDownloads(overview = DownloadOverview(otherServers = DownloadShare(3, 6L * GIB)))
        val actions = fake.actions()
        val scene = scene(actions, height = 900) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            assertTrue("6 GB used by downloads from another server" in texts(scene), "${texts(scene)}")
            assertFalse(DELETE_ALL in texts(scene), "nothing of this server to delete")
            click(clickable(scene, "Delete"))
            frames(scene)
            assertTrue(DELETE_OTHER_SERVERS_TITLE in texts(scene), "${texts(scene)}")
            assertTrue(fake.calls.isEmpty())
            click(clickable(scene, "Delete"))
            frames(scene)
            assertEquals(listOf("deleteOtherServers"), fake.calls)
            assertTrue(texts(scene).none { it.contains("another server") }, "${texts(scene)}")
        } finally { scene.close() }
    }

    @Test fun aProfileThatSeesOnlyItsOwnGetsNoHintOfOthers() {
        val own = item(FakeDownloads.movie(), DownloadState.Completed, done = 2 * GIB)
        val fake = FakeDownloads(listOf(own), overview = DownloadOverview(all = DownloadShare(1, 2L * GIB)))
        val actions = fake.actions()
        val scene = scene(actions, height = 900) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            click(clickable(scene, DELETE_ALL))
            frames(scene)
            assertTrue("This deletes 1 download and frees 2 GB on this device." in texts(scene), "${texts(scene)}")
            assertTrue(texts(scene).none { it.contains("profile") || it.contains("server") }, "${texts(scene)}")
        } finally { scene.close() }
    }

    @Test fun focusMovesToTheNextRowAfterADelete() {
        val fake = FakeDownloads(overview = DownloadOverview(others, DownloadShare(3, 6L * GIB)))
        val actions = fake.actions()
        val scene = scene(actions, height = 1400) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
        try {
            frames(scene)
            for ((gone, next) in listOf("Kite Club" to "Lantern Road", "Lantern Road" to "Orchard Street")) {
                described(scene, "Delete $gone").let { node ->
                    assertTrue(node.config[SemanticsActions.RequestFocus].action!!.invoke())
                    frames(scene)
                }
                click(described(scene, "Delete $gone"))
                frames(scene)
                click(clickable(scene, "Delete"))
                frames(scene)
                assertTrue(described(scene, "Delete $next").config[SemanticsProperties.Focused], "focus after deleting $gone")
            }
        } finally { scene.close() }
    }

    @Test fun focusMovesPastADeletedSeries() {
        val mikas = listOf(other("p2", FakeDownloads.movie("tt-kite", "Kite Club")), series("p2", 1), series("p2", 2))
        val robins = listOf(other("p3", FakeDownloads.movie("tt-orchard", "Orchard Street")))
        for ((below, next) in listOf(listOf(ProfileDownloads("p3", "Robin", robins)) to "Orchard Street", emptyList<ProfileDownloads>() to "Kite Club")) {
            val actions = FakeDownloads(overview = DownloadOverview(listOf(ProfileDownloads("p2", "Mika", mikas)) + below)).actions()
            val scene = scene(actions, height = 1400) { DownloadsScreen(actions, offline = false, browse = {}, showTitle = false) }
            try {
                frames(scene)
                assertTrue(described(scene, "Delete Harbour Nights").config[SemanticsActions.RequestFocus].action!!.invoke())
                frames(scene)
                click(described(scene, "Delete Harbour Nights"))
                frames(scene)
                click(clickable(scene, "Delete"))
                frames(scene)
                assertFalse("Harbour Nights" in texts(scene))
                assertTrue(described(scene, "Delete $next").config[SemanticsProperties.Focused], "focus goes to $next")
            } finally { scene.close() }
        }
    }

    private fun customAction(node: SemanticsNode, label: String) {
        val action = node.config.getOrNull(SemanticsActions.CustomActions)?.firstOrNull { it.label == label } ?: fail("no '$label' action")
        assertTrue(action.action())
    }

    private fun scene(actions: DownloadActions, width: Int = 400, height: Int = 600, textSize: Float = 1f,
        content: @Composable () -> Unit) =
        uiScene(width, height, Density(1f, textSize)) { ViptvTheme {
            val index = rememberDownloadIndex(actions)
            CompositionLocalProvider(LocalDownloadActions provides actions, LocalDownloadIndex provides index) {
                Box(Modifier.fillMaxSize().background(Palette.background)) { content() }
            }
        } }

    private fun assertWhole(scene: ImageComposeScene, lines: List<String>, where: String) {
        val drawn = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }.flatMap { node ->
            mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }
        }
        for (line in lines) {
            val found = drawn.filter { it.layoutInput.text.text == line }
            assertTrue(found.isNotEmpty(), "$where: no '$line'")
            assertTrue(found.none { it.didOverflowHeight || it.isLineEllipsized(it.lineCount - 1) }, "$where: '$line' is cut")
        }
    }

    private fun frames(scene: ImageComposeScene) = repeat(12) { scene.renderFrame(it * 16_666_667L) }
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun text(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
    private fun texts(scene: ImageComposeScene) = nodes(scene).map(::text)
    private fun description(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(", ").orEmpty()
    private fun described(scene: ImageComposeScene, label: String) =
        nodes(scene).lastOrNull { description(it) == label && it.config.contains(SemanticsActions.OnClick) } ?: fail("no control '$label'")
    private fun clickable(scene: ImageComposeScene, label: String) = clickable(scene) { it == label }
    private fun clickable(scene: ImageComposeScene, match: (String) -> Boolean) =
        nodes(scene).lastOrNull { match(text(it)) && it.config.contains(SemanticsActions.OnClick) } ?: fail("no clickable match in ${texts(scene)}")
    private fun button(scene: ImageComposeScene, label: String) =
        nodes(scene).lastOrNull { text(it) == label && it.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button }
            ?: fail("no button '$label' in ${texts(scene)}")
    private fun menuRow(scene: ImageComposeScene, label: String) =
        nodes(scene).lastOrNull {
            it.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Button &&
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.text == label
        } ?: fail("no menu row '$label' in ${texts(scene)}")
    private fun click(node: SemanticsNode) { assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke()) }
}
