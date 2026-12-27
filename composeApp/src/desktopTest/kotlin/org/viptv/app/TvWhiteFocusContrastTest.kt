@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.components.SelectOption
import org.viptv.app.components.SegmentedControl
import org.viptv.app.components.SearchableSelect
import org.viptv.app.components.ToggleSelect
import org.viptv.app.connection.HistoryDisplay
import org.viptv.app.connection.SourceCredentialField
import org.viptv.app.connection.SourceIntegrationSchema
import org.viptv.app.connection.SourceIntegrationSnapshot
import org.viptv.app.connection.XtreamConnection
import org.viptv.app.connection.XtreamRefresh
import org.viptv.app.connection.XtreamScopes
import org.viptv.app.features.calendar.CalendarEntry
import org.viptv.app.features.calendar.CalendarWatchedTint
import org.viptv.app.features.calendar.TvCalendarRow
import org.viptv.app.features.details.TvSeasonSelector
import org.viptv.app.features.history.TvHistoryScreen
import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveGuideChannelCell
import org.viptv.app.features.live.LiveGuideLiveBlock
import org.viptv.app.features.live.LiveGuideMark
import org.viptv.app.features.live.LiveGuideProgrammeBlock
import org.viptv.app.features.live.LiveGuideRowHeight
import org.viptv.app.features.live.LiveGuideType
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.features.live.LocalLiveGuideType
import org.viptv.app.features.player.SubtitleSelection
import org.viptv.app.features.player.subtitleTrackErrorCopy
import org.viptv.app.features.player.TvPlaybackTrackPicker
import org.viptv.app.features.settings.AccentChoices
import org.viptv.app.features.settings.TvDialogAction
import org.viptv.app.features.settings.TvDialogToggle
import org.viptv.app.features.settings.TvSettingsRow
import org.viptv.app.features.settings.TvSourceIntegrationList
import org.viptv.app.features.settings.TvXtreamPage
import org.viptv.app.features.sources.TvSourceInfo
import org.viptv.app.features.sources.TvSourceRow
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.player.PlaybackTrack
import org.viptv.app.player.PlaybackTracks
import org.viptv.app.theme.LocalAccent
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.HistoryEntry
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import org.viptv.engine.wire.SourcePresentation

@TestTimeout(300)
@RunWith(CaseRunner::class)
class TvWhiteFocusContrastTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val now = 1_000_000_000L
    private val card = Card(MediaIdentity("fixture-card", "series", emptyList()), provider_id = "fixture",
        title = "Fixture Show", badges = emptyList())
    private val calendarEntry = CalendarEntry("fixture-entry", "day", "8:00 PM", card, subtitle = "S1 E2 · Fixture episode · Fixture",
        aired = false, airMillis = now + 24 * 60 * 60_000L, watched = true,
        source = org.viptv.app.features.calendar.CalendarSource.Library)
    private val xtream = XtreamConnection(1, "Fixture lineup", XtreamScopes(true, true, true, true), true, XtreamRefresh("succeeded", null))
    private val integration = SourceIntegrationSchema("fixture", "Fixture source", "Ready", runtime_enabled = true,
        credential_fields = listOf(SourceCredentialField("key", "API key")), connection_id = "c1")
    private val source = SourceCandidate("one", "addon:1", "Fixture 1080p", detail = "Fixture release text", quality_height = 1080,
        delivery = "direct", presentation = SourcePresentation(provider_name = "Fixture"))
    private val channel = LiveChannel(Card(MediaIdentity("ch-1", "channel", emptyList()), provider_id = "fixture",
        title = "Harbour News", badges = emptyList()), number = "101", category = "News", favorite = true,
        qualityLabel = "1080p", sourceCount = 2, programs = listOf(LiveProgram("p-1", "Evening News", 0, 60, flag = "LIVE")))
    private val program = LiveProgram("p-1", "Evening News", 0, 60, flag = "LIVE")
    private val historyCard = Card(MediaIdentity("fixture-history", "movie", emptyList()), provider_id = "fixture",
        title = "Fixture History Title", badges = emptyList())

    private class Specimen(val name: String, val width: Int, val height: Int, val focusLabel: String?, val content: @Composable () -> Unit)

    private fun specimens(): List<Specimen> = listOf(
        Specimen("calendar-row", 1280, 240, "Fixture Show") {
            TvCalendarRow(calendarEntry, 1f, true, null, null, FocusRequester.Cancel, {}, {}, nowMillis = now)
        },
        Specimen("settings-switch", 1100, 160, "Show ratings on cards") {
            TvSettingsRow("Show ratings on cards", "Use ratings to tailor Home", 1f, checked = true, activate = {})
        },
        Specimen("settings-danger", 1100, 160, "Delete profile") {
            TvSettingsRow("Delete profile", "Removes the profile and its list", 1f, value = "Change",
                labelColor = Palette.danger, activate = {})
        },
        Specimen("dialog-action-danger", 800, 160, "Remove") {
            Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                TvDialogAction(1f, "Remove", danger = true) {}
            }
        },
        Specimen("dialog-toggle", 1100, 180, "Allow this add-on to receive what this profile watches") {
            TvDialogToggle("Allow this add-on to receive what this profile watches",
                "Share what this profile plays with the add-on's tracking service.", true, 1f, null) {}
        },
        Specimen("xtream-scope", 1920, 1080, "Connection enabled") {
            TvXtreamPage(xtream, creating = false, defaultLive = false, busy = false, error = null, canManage = true,
                manageNote = "", scale = 1f, close = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> },
                replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        },
        Specimen("xtream-remove", 1920, 1080, "Remove connection") {
            TvXtreamPage(xtream, creating = false, defaultLive = false, busy = false, error = null, canManage = true,
                manageNote = "", scale = 1f, close = {}, create = { _, _, _, _, _, _ -> }, update = { _, _, _, _ -> },
                replacePassword = { _, _, _ -> }, sync = {}, setDefault = {}, remove = {})
        },
        Specimen("integration-remove", 1400, 700, "Remove") {
            TvSourceIntegrationList(SourceIntegrationSnapshot(listOf(integration)), loaded = true, busy = false, error = null,
                retry = {}, configure = {}, remove = {}, scale = 1f, profileName = "Sam", showHeading = false)
        },
        Specimen("playback-error", 1920, 1080, "Subtitles English") {
            TvPlaybackTrackPicker(PlaybackTracks(audio = listOf(PlaybackTrack(1, "Dialogue English", true)),
                subtitles = listOf(PlaybackTrack(3, "English", true), PlaybackTrack(4, "Subtitles English", false))), ProfilePreferences(), {}, 1f, {}, {},
                dismissChanged = {}, subtitleError = SubtitleSelection.Track(4))
        },
        Specimen("live-guide-lit", 1200, 320, null) {
            CompositionLocalProvider(LocalLiveGuideType provides LiveGuideType.Tv) {
                Column(Modifier.padding(16.dp)) {
                    LiveGuideChannelCell(channel, LiveGuideMark.Lit, onClick = {})
                    LiveGuideProgrammeBlock(program, LiveGuideMark.Lit, onNow = true,
                        modifier = Modifier.width(440.dp).height(LiveGuideRowHeight), onClick = {})
                    LiveGuideLiveBlock(channel, LiveGuideMark.Lit, Modifier.width(440.dp).height(LiveGuideRowHeight), onClick = {})
                }
            }
        },
        Specimen("source-row", 1400, 240, "Fixture") {
            TvSourceRow(source, TvSourceInfo(quality = "1080p"), 1f, null, enabled = true, choose = {})
        },
        Specimen("season-selector", 1200, 140, "Season 1") {
            TvSeasonSelector(listOf(1L, 2L), active = 1L, scale = 1f, seasonFocus = remember { FocusRequester() },
                restoreEpisodes = { false }, select = {}, returnHero = {}, entered = {})
        },
        Specimen("segmented-control", 800, 140, "Buttons") {
            SegmentedControl(listOf("Buttons", "Swipe"), selected = 0, select = {}, modifier = Modifier.fillMaxWidth())
        },
        Specimen("toggle-select", 800, 140, "Free only") {
            ToggleSelect("Free only", on = true, onChange = {}, modifier = Modifier.width(320.dp))
        },
        Specimen("searchable-select", 800, 140, "Genre") {
            SearchableSelect("Genre", listOf(SelectOption("action", "Action")), selected = listOf("action"),
                onChange = {}, open = remember { mutableStateOf(false) })
        },
        Specimen("history-row", 1440, 800, "Fixture History Title") {
            TvHistoryScreen(listOf(HistoryDisplay(HistoryEntry(historyCard, 1L), "Today", position = 30.0, duration = 100.0,
                watched = false, resumeActive = true)), busy = false, error = null, open = {}, clear = {})
        },
    )

    private class Measurement(val label: String, val ink: Int, val background: Int, val contrast: Double)

    private inner class Shot(private val specimen: Specimen, private val accent: Long, private val focused: Boolean) : AutoCloseable {
        private var frame = 0L
        private val scene = uiScene((specimen.width * RenderDensity).toInt(), (specimen.height * RenderDensity).toInt(), Density(RenderDensity)) {
            CompositionLocalProvider(LocalAccent provides Color(accent)) {
                ViptvTheme(television = true) {
                    Box(Modifier.fillMaxSize().background(Palette.background)) { specimen.content() }
                }
            }
        }

        fun until(what: String, condition: () -> Boolean) { frame = scene.renderUntil(from = frame, what = what, condition = condition) }

        fun frames(count: Int) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }

        fun activate(label: String) {
            val target = allNodes().firstOrNull { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    (labelOf(node).contains(label) || flatten(node).any { labelOf(it).contains(label) })
            }
            val action = target?.config?.getOrNull(SemanticsActions.OnClick)?.action
            assertTrue(action != null && action.invoke(), "${specimen.name} has no clickable '$label'")
            frames(2)
        }

        fun openXtreamEdit() {
            activate("Edit name and content")
            until("the connection form") { node("Connection enabled") != null }
            frames(SettleFrames)
        }

        fun focus() {
            val label = specimen.focusLabel.orEmpty()
            val target = allNodes().firstOrNull { node ->
                node.config.contains(SemanticsActions.RequestFocus) &&
                    (labelOf(node).contains(label) || flatten(node).any { labelOf(it).contains(label) })
            }
            val action = target?.config?.getOrNull(SemanticsActions.RequestFocus)?.action
            assertTrue(action != null && action.invoke(), "${specimen.name} has no focusable '$label'")
            frame = scene.renderUntil(from = frame, what = "${specimen.name} focused") {
                allNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true &&
                        (labelOf(node).contains(label) || flatten(node).any { labelOf(it).contains(label) })
                }
            }
        }

        fun measurements(): List<Measurement> = measure(renderBitmap())

        fun renderBitmap(): Bitmap = scene.render(frame * FRAME_NANOS).use { Bitmap.makeFromImage(it) }

        fun node(text: String): SemanticsNode? = allNodes().firstOrNull { labelOf(it) == text }

        fun allNodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        fun leafNodes(): List<SemanticsNode> = allNodes().filter { node ->
            val label = labelOf(node)
            node.children.isEmpty() && label.any { it.isLetterOrDigit() } &&
                (node.config.contains(SemanticsProperties.Text) ||
                    (node.config.contains(SemanticsProperties.ContentDescription) &&
                        maxOf(node.boundsInRoot.width, node.boundsInRoot.height) <= 48f))
        }

        private fun measure(pixels: Bitmap): List<Measurement> = leafNodes().mapNotNull { node -> measureNode(node, pixels) }

        private fun measureNode(node: SemanticsNode, pixels: Bitmap): Measurement? {
            val label = labelOf(node)
            if (label.isEmpty()) return null
            val box = node.boundsInRoot.intersect(Rect(0f, 0f, pixels.width.toFloat(), pixels.height.toFloat()))
            if (box.width < 2f || box.height < 2f) return null
            val around = ArrayList<Int>()
            for (y in (box.top.toInt() - RingPixels)..(box.bottom.toInt() + RingPixels)) for (x in (box.left.toInt() - RingPixels)..(box.right.toInt() + RingPixels)) {
                if (x < 0 || y < 0 || x >= pixels.width || y >= pixels.height) continue
                if (x in box.left.toInt() until box.right.toInt() && y in box.top.toInt() until box.bottom.toInt()) continue
                around += pixels.getColor(x, y)
            }
            if (around.isEmpty()) return null
            val background = around.sortedBy(::luminance)[around.size / 2]
            var drawn = background
            var drawnContrast = 1.0
            for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) {
                val colour = pixels.getColor(x, y)
                val value = contrast(colour, background)
                if (value > drawnContrast) { drawnContrast = value; drawn = colour }
            }
            val ink = Inks.minByOrNull { distance(it, drawn) }?.takeIf { distance(it, drawn) <= InkTolerance } ?: drawn
            return Measurement(label, ink, background, contrast(ink, background))
        }

        fun capture(directory: String?) {
            if (directory == null) return
            File(directory).mkdirs()
            val safe = "${specimen.name}-${AccentChoices.firstOrNull { it.color == accent }?.name?.lowercase() ?: accent}"
            scene.render(frame * FRAME_NANOS).use { image ->
                image.encodeToData()!!.use { File(directory, "$safe.png").writeBytes(it.bytes) }
            }
        }

        override fun close() = scene.close()
    }

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)

    private fun labelOf(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.trim().orEmpty()
            .ifEmpty { node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")?.trim().orEmpty() }

    private fun renderDir(): String? = System.getenv("VIPTV_WHITE_FOCUS_RENDERS")

    private val accents = AccentChoices.map { it.name }
    private fun choice(name: String) = AccentChoices.single { it.name == name }

    @Test @Each("accents") fun focusedTvControlsKeepFourAndAHalfToOneForEveryAccent(accentName: String): Unit = runBlocking {
        val failures = mutableListOf<String>()
        val choice = choice(accentName)
        for (specimen in specimens()) {
            Shot(specimen, choice.color, focused = true).use { shot ->
                shot.until("${specimen.name} to compose") { shot.leafNodes().isNotEmpty() }
                if (specimen.name == "xtream-scope") shot.openXtreamEdit()
                specimen.focusLabel?.let { shot.focus() }
                shot.frames(SettleFrames)
                val measurements = shot.measurements()
                assertTrue(measurements.isNotEmpty(), "${specimen.name} drew no text or icon")
                measurements.filter { it.contrast < 4.5 }.forEach { line ->
                    failures += "${specimen.name} (${choice.name}) draws \"${line.label}\" at ${"%.2f".format(line.contrast)}:1 " +
                        "(${"#%06X".format(line.ink and 0xFFFFFF)} on ${"#%06X".format(line.background and 0xFFFFFF)})"
                }
                shot.capture(renderDir())
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test @Each("accents") fun unfocusedTvControlsKeepTheirColoursForEveryAccent(accentName: String): Unit = runBlocking {
        val choice = choice(accentName)
        val accent = Color(choice.color).toArgb()
        val byName = specimens().associateBy { it.name }
        fun shot(name: String) = Shot(byName.getValue(name), choice.color, focused = false)

        shot("calendar-row").use { shot ->
            shot.until("calendar row") { shot.node("in 1d") != null }
            shot.frames(SettleFrames)
            val pixels = shot.renderBitmap()
            val expected = mapOf(
                "in 1d" to accent,
                "Your show" to accent,
                "Watched" to CalendarWatchedTint.toArgb(),
                "Fixture Show" to Palette.text.toArgb(),
            )
            expected.forEach { (label, ink) ->
                val measured = shot.measurements().first { it.label == label }
                assertEquals(ink, measured.ink, "${choice.name}: unfocused \"$label\" keeps its colour")
            }
            val subtitle = shot.node("S1 E2 · Fixture episode · Fixture")!!
            assertEquals(Palette.secondary.toArgb(), measureNode(shot, subtitle, pixels).ink, "${choice.name}: unfocused subtitle stays secondary")
        }

        for (name in listOf("settings-switch", "dialog-toggle")) shot(name).use { shot ->
            shot.until(name) { shot.leafNodes().isNotEmpty() }
            shot.frames(SettleFrames)
            val track = switchTrackPixel(shot, name, shot.renderBitmap())
            assertTrue(distance(track, accent) <= 6, "${choice.name}: unfocused $name keeps its accent switch track, saw ${Integer.toHexString(track)}")
        }

        for (name in listOf("settings-danger", "dialog-action-danger", "xtream-remove", "integration-remove", "playback-error")) shot(name).use { shot ->
            shot.until(name) { shot.leafNodes().isNotEmpty() }
            shot.frames(SettleFrames)
            val labels = shot.measurements().associateBy { it.label }
            val dangerLabel = when (name) {
                "settings-danger" -> "Delete profile"
                "dialog-action-danger" -> "Remove"
                "xtream-remove" -> "Remove connection"
                "integration-remove" -> "Remove"
                else -> subtitleTrackErrorCopy
            }
            assertEquals(Palette.danger.toArgb(), labels.getValue(dangerLabel).ink, "${choice.name}: unfocused $name keeps the danger colour")
            if (name == "playback-error") {
                val timingLabels = listOf("Subtitle sync", "Subtitle timing unavailable for this track", "Audio sync", "Audio timing unavailable here")
                timingLabels.forEach { label ->
                    val contrast = labels.getValue(label).contrast
                    assertTrue(contrast >= 4.5, "${choice.name}: unfocused $label has ${"%.2f".format(contrast)}:1 contrast")
                }
            }
        }

        shot("xtream-scope").use { shot ->
            shot.until("xtream actions") { shot.node("Remove connection") != null }
            shot.openXtreamEdit()
            val bitmap = shot.renderBitmap()
            val row = shot.allNodes().first { node -> node.config.contains(SemanticsActions.OnClick) &&
                flatten(node).any { labelOf(it) == "Connection enabled" } }
            assertEquals(Palette.text.toArgb(), bitmap.getColor((row.boundsInRoot.left + 26 * RenderDensity).toInt(),
                (row.boundsInRoot.center.y - 4 * RenderDensity).toInt()),
                "${choice.name}: unfocused checked scope box keeps its light fill")
        }
    }

    @Test @Each("accents") fun focusedSwitchAndScopeControlsUseDarkInkForEveryAccent(accentName: String): Unit = runBlocking {
        val byName = specimens().associateBy { it.name }
        val choice = choice(accentName)
        val accent = Color(choice.color).toArgb()
        for (name in listOf("settings-switch", "dialog-toggle")) {
            Shot(byName.getValue(name), choice.color, focused = false).use { shot ->
                shot.until(name) { shot.leafNodes().isNotEmpty() }
                shot.frames(SettleFrames)
                val track = switchTrackPixel(shot, name, shot.renderBitmap())
                assertTrue(distance(track, accent) <= 6, "${choice.name}: unfocused $name keeps its accent switch track")
            }
            Shot(byName.getValue(name), choice.color, focused = true).use { shot ->
                shot.until(name) { shot.leafNodes().isNotEmpty() }
                shot.focus()
                shot.frames(SettleFrames)
                val track = switchTrackPixel(shot, name, shot.renderBitmap())
                assertEquals(Palette.background.toArgb(), track, "${choice.name}: focused $name draws the switch track in dark ink")
            }
        }
        Shot(byName.getValue("xtream-scope"), choice.color, focused = true).use { shot ->
            shot.until("xtream actions") { shot.node("Remove connection") != null }
            shot.openXtreamEdit()
            shot.focus()
            shot.frames(SettleFrames)
            val bitmap = shot.renderBitmap()
            val row = shot.allNodes().first { node -> node.config.contains(SemanticsProperties.Focused) && node.config.contains(SemanticsActions.OnClick) }
            val box = bitmap.getColor((row.boundsInRoot.left + 26 * RenderDensity).toInt(), (row.boundsInRoot.center.y - 4 * RenderDensity).toInt())
            val white = Palette.text.toArgb()
            assertTrue(contrast(box, white) >= 4.5,
                "${choice.name}: focused checked scope box reads ${"%.2f".format(contrast(box, white))}:1 on the white row")
        }
    }

    private fun measureNode(shot: Shot, node: SemanticsNode, pixels: Bitmap): Measurement {
        val box = node.boundsInRoot
        val background = pixels.getColor((box.right.toInt() + 2).coerceAtMost(pixels.width - 1), box.center.y.toInt())
        var drawn = background
        var drawnContrast = 1.0
        for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) {
            val colour = pixels.getColor(x, y)
            val value = contrast(colour, background)
            if (value > drawnContrast) { drawnContrast = value; drawn = colour }
        }
        val ink = Inks.minByOrNull { distance(it, drawn) }?.takeIf { distance(it, drawn) <= InkTolerance } ?: drawn
        return Measurement(labelOf(node), ink, background, contrast(ink, background))
    }

    private fun switchTrackPixel(shot: Shot, name: String, pixels: Bitmap): Int {
        val label = if (name == "settings-switch") "Show ratings on cards" else "Allow this add-on to receive what this profile watches"
        val row = shot.allNodes().first { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                (labelOf(node).contains(label) || flatten(node).any { labelOf(it).contains(label) })
        }
        assertTrue(row.config.getOrNull(SemanticsProperties.Role) == Role.Switch, "$name is a switch row")
        val padding = if (name == "settings-switch") 28 else 24
        val x = (row.boundsInRoot.right - (padding + 68 - 12) * RenderDensity).roundToInt()
        val y = row.boundsInRoot.center.y.roundToInt()
        return pixels.getColor(x, y)
    }

    private companion object {
        const val RenderDensity = 2f
        const val RingPixels = 3
        const val SettleFrames = 30
        const val InkTolerance = 24
        val OnLightSecondary = 0xFF4A4945.toInt()
        val OnLightDanger = 0xFFB42318.toInt()
        val Inks = (listOf(Palette.background, Palette.surface, Palette.dialog, Palette.raised, Palette.surface3, Palette.text, Palette.body,
            Palette.secondary, Palette.tertiary, Palette.danger, Palette.segmentIntro, Palette.segmentRecap, Palette.segmentCredits,
            CalendarWatchedTint, Color(OnLightSecondary), Color(OnLightDanger), Color.White)
            + AccentChoices.map { Color(it.color) }).map(Color::toArgb).distinct()
    }
}

private fun luminance(argb: Int): Double {
    fun channel(shift: Int): Double {
        val value = ((argb shr shift) and 0xFF) / 255.0
        return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}

private fun distance(first: Int, second: Int): Int {
    fun channel(shift: Int) = kotlin.math.abs(((first shr shift) and 0xFF) - ((second shr shift) and 0xFF))
    return maxOf(channel(16), maxOf(channel(8), channel(0)))
}

private fun contrast(a: Int, b: Int): Double {
    val first = luminance(a)
    val second = luminance(b)
    return (max(first, second) + 0.05) / (min(first, second) + 0.05)
}
