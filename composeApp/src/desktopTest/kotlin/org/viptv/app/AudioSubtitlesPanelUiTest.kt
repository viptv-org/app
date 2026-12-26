package org.viptv.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.runner.RunWith
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.state.*
import org.viptv.app.features.player.PLAYER_SETTINGS_LINK
import org.viptv.app.player.*
import org.viptv.app.theme.ViptvTheme
import org.junit.Rule
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
@RunWith(CaseRunner::class)
class AudioSubtitlesPanelUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()
    private val title = org.viptv.engine.wire.Card(org.viptv.engine.wire.MediaIdentity("m", "movie", emptyList()),
        provider_id = "metadata", title = "Movie", badges = emptyList())
    private var frame = 0L
    private val progress = PlayerFact.Progress(842_000, 3_132_000)
    private fun frames(scene: ImageComposeScene, count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun texts(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private fun clickable(scene: ImageComposeScene, value: String) = nodes(scene).filter { it.config.contains(SemanticsActions.OnClick) }
        .firstOrNull { node -> texts(node).contains(value) || flatten(node).any { texts(it).contains(value) } }
    private fun click(scene: ImageComposeScene, value: String) {
        scene.clickWhenReady(what = "a clickable '$value'") { clickable(scene, value) }
    }
    private fun reveal(scene: ImageComposeScene, label: String, minimumHeight: Float = 32f): SemanticsNode {
        val control = assertNotNull(clickable(scene, label), "No $label control")
        if (control.boundsInRoot.height < minimumHeight) {
            assertTrue(control.config[SemanticsActions.RequestFocus].action!!.invoke())
            frame = scene.renderUntil(from = frame, what = "complete '$label' control") {
                (clickable(scene, label)?.boundsInRoot?.height ?: 0f) >= minimumHeight
            }
        }
        return requireNotNull(clickable(scene, label))
    }

    private fun shows(scene: ImageComposeScene, value: String) = nodes(scene).any { texts(it).contains(value) }

    private fun subtitles(vararg ids: Int) = ids.map { id ->
        PlaybackTrack(id, when (id) { 3 -> "English"; 4 -> "English (SDH)"; 5 -> "Spanish"; else -> "English" }, id == 3, "en")
    }

    private val styled = ProfilePreferences(subtitle_edge_style = "auto", subtitle_lift = 0)

    private fun scene(width: Int, height: Int, phone: Boolean, audio: List<PlaybackTrack>, subs: List<PlaybackTrack>,
        preferences: () -> ProfilePreferences = { styled }, update: (ProfilePreferences) -> Unit = {}): ImageComposeScene {
        val facts = kotlinx.coroutines.flow.MutableSharedFlow<PlayerFact>(replay = 1)
        facts.tryEmit(PlayerFact.Tracks(PlaybackTracks(audio, subs)))
        return ImageComposeScene(width, height, Density(1f)) { ViptvTheme {
            org.viptv.app.features.player.PlayerScreen(null, true, {}, {}, {}, title = title, preview = progress,
                phone = phone, externalFacts = facts, openSettings = {}, preferences = preferences(), updatePreferences = update)
        } }
    }

    @Test fun subtitleRowsShareOneHeightAndThePanelStaysInsideThePlayer() {
        val audio = listOf(PlaybackTrack(1, "English · 5.1", true, "en"), PlaybackTrack(2, "Japanese · Stereo", false, "ja"))
        for (width in listOf(1280, 1440)) {
            val scene = scene(width, 900, phone = false, audio = audio, subs = subtitles(3, 4, 5))
            try {
                frames(scene); click(scene, "Audio and subtitles"); frames(scene, 20)
                assertTrue(shows(scene, "Audio & subtitles"))
                val rows = listOf("Off", "English", "English (SDH)", "Spanish")
                val heights = rows.map { label -> reveal(scene, label, 63f).boundsInRoot.height }
                assertTrue(heights.all { it == heights.first() }, "Rows must share one height at $width: $heights")
                val link = assertNotNull(clickable(scene, PLAYER_SETTINGS_LINK)).boundsInRoot
                assertTrue(link.right <= width && link.bottom <= 900, "The panel footer escapes the player at $width: $link")
                val panelBottom = assertNotNull(nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio and subtitles" }, "No panel at $width").boundsInRoot.bottom
                val timelineTop = assertNotNull(nodes(scene).firstOrNull { texts(it).contains("14:02") }, "No timeline at $width").boundsInRoot.top
                assertTrue(panelBottom < timelineTop, "The panel bottom ($panelBottom) must sit above the timeline ($timelineTop) at $width")
            } finally { scene.close() }
        }
    }

    @Test fun everyInlineSettingIsFullyDrawnBelowTheTwoTrackColumns() {
        val audio = listOf(PlaybackTrack(1, "English · 5.1", true, "en"), PlaybackTrack(2, "Japanese · Stereo", false, "ja"))
        for ((width, height) in listOf(1280 to 800, 1440 to 900)) {
            val scene = scene(width, height, phone = false, audio = audio, subs = subtitles(3, 4, 5))
            try {
                frames(scene); click(scene, "Audio and subtitles"); frames(scene, 20)
                val off = assertNotNull(clickable(scene, "Off"), "No subtitle rows at $width").boundsInRoot
                val settings = listOf("Always", "Default", "Medium", "Box", "Text colour Yellow", "Shadow", "High")
                val bounds = settings.associateWith { label -> reveal(scene, label).boundsInRoot }
                bounds.forEach { (label, box) ->
                    assertTrue(box.height >= 32f, "$width: the $label setting is cut to ${box.height}")
                    assertTrue(off.height >= 48, "$width: Off is a full track row before scrolling")
                    assertTrue(box.bottom <= height && box.right <= width, "$width: the $label setting leaves the player: $box")
                }
                for (colour in listOf("White", "Yellow", "Blue", "Green")) {
                    val swatch = reveal(scene, "Text colour $colour", 43f).boundsInRoot
                    assertEquals(swatch.height, swatch.width, "$width: $colour is round")
                }
                val link = assertNotNull(clickable(scene, PLAYER_SETTINGS_LINK), "No footer at $width").boundsInRoot
                val lowest = bounds.values.maxBy { it.bottom }
                assertTrue(lowest.bottom <= link.top, "$width: the lowest inline setting ($lowest) is cut by the footer ($link)")
            } finally { scene.close() }
        }
    }

    @Test fun providerLanguageOpensExactReleasesAndKeepsTheOldSelectionWhileLoading() {
        val embedded = PlaybackTrack(3, "English (SDH)", true, "en", name = "English (SDH)")
        val providers = listOf(
            PlaybackTrack(-1, "Release A · OpenSubtitles", false, "en"),
            PlaybackTrack(-2, "Release B · OpenSubtitles", false, "en"),
        )
        val commands = mutableListOf<PlayerCommand.SelectTrack>()
        var pending by mutableStateOf<org.viptv.app.features.player.SubtitleSelection?>(null)
        val scene = ImageComposeScene(1280, 800, Density(1f)) { ViptvTheme {
            org.viptv.app.features.player.PlaybackTrackPicker(PlaybackTracks(subtitles = listOf(embedded) + providers),
                { command -> commands += command; pending = org.viptv.app.features.player.SubtitleSelection.of(command.id) },
                {}, phone = false, styled, {}, "#BF000000", androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                pendingSubtitle = pending)
        } }
        try {
            scene.renderUntil { clickable(scene, "2 releases") != null }
            click(scene, "2 releases")
            assertTrue(commands.isEmpty())
            scene.renderUntil { clickable(scene, "Release B") != null }
            click(scene, "Release B")
            assertEquals(listOf(PlayerCommand.SelectTrack(PlaybackTrackKind.Subtitle, -2)), commands)
            scene.renderUntil { selected(scene, "English (SDH)") == true }
            assertEquals(false, selected(scene, "Release B"))
        } finally { scene.close() }
    }

    @Test fun oneOrNoAudioTrackCollapsesToDefaultAudio() {
        for (audio in listOf(listOf(PlaybackTrack(1, "English · 5.1", true, "en")), emptyList())) {
            val scene = scene(1280, 900, phone = false, audio = audio, subs = subtitles(3))
            try {
                frames(scene); click(scene, "Audio and subtitles"); frames(scene, 20)
                assertTrue(shows(scene, "Default audio"), "Single or no audio must collapse")
                assertFalse(shows(scene, "English · 5.1"), "The lone audio name must not list")
            } finally { scene.close() }
        }
    }

    data class Window(val width: Int, val height: Int, val phone: Boolean) {
        override fun toString() = "${width}x$height"
    }

    private val windows = listOf(Window(1280, 800, phone = false), Window(1440, 900, phone = false), Window(390, 844, phone = true))

    @Test @Each("windows") fun escapeClosesOnlyThePanelOnDesktopAndWeb(window: Window) {
        val (width, height, phone) = window
        for (focusRow in listOf(false, true)) {
            val player = Player(width, height, phone)
            try {
                player.frames()
                player.click(if (phone) "Audio & subtitles" else "Audio and subtitles")
                player.frames(20)
                assertTrue(player.panelOpen(), "$width×$height: the panel did not open")
                if (focusRow) player.focus("English")
                else assertEquals("English", player.focused(), "$width×$height: opening the panel must put keyboard focus inside it")
                player.key(Key.Escape)
                assertFalse(player.panelOpen(), "$width×$height: Escape left the panel open (focusRow=$focusRow)")
                assertEquals(0, player.closed, "$width×$height: Escape with the panel open closed the player (focusRow=$focusRow)")
                player.focus("Play")
                player.key(Key.Escape)
                assertEquals(1, player.closed, "$width×$height: Escape with the panel closed must close the player (focusRow=$focusRow)")
            } finally { player.close() }
        }
    }

    private inner class Player(val width: Int, val height: Int, private val phone: Boolean) {
        var closed = 0
        private val facts = kotlinx.coroutines.flow.MutableSharedFlow<PlayerFact>(replay = 1).apply {
            tryEmit(PlayerFact.Tracks(PlaybackTracks(listOf(PlaybackTrack(1, "English · 5.1", true, "en")), subtitles(3, 5))))
        }
        val scene = ImageComposeScene(width, height, Density(1f)) { ViptvTheme {
            org.viptv.app.features.player.PlayerScreen(null, true, {}, {}, { closed++ }, title = title, preview = progress,
                phone = phone, externalFacts = facts, openSettings = {})
        } }
        fun frames(count: Int = 16) = repeat(count) { scene.render(frame++ * 16_666_667L).close() }
        fun key(value: Key) {
            scene.sendKeyEvent(KeyEvent(value, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(value, KeyEventType.KeyUp)); frames()
        }
        fun focus(value: String) {
            assertNotNull(clickable(scene, value), "No focusable \"$value\"").config[SemanticsActions.RequestFocus].action!!.invoke(); frames()
        }
        fun focused() = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
            ?.let { node -> texts(node).firstOrNull() }
        fun panelOpen() = nodes(scene).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Audio and subtitles" }
        fun click(value: String) = click(scene, value)
        fun close() = scene.close()
    }

    @Test fun inlineSettingSegmentLabelsFitBesideTheirPillEdges() {
        val audio = listOf(PlaybackTrack(1, "English · 5.1", true, "en"), PlaybackTrack(2, "Japanese · Stereo", false, "ja"))
        for ((width, height) in listOf(1280 to 800, 1440 to 900)) {
            val scene = scene(width, height, phone = false, audio = audio, subs = subtitles(3, 4, 5))
            try {
                frames(scene); click(scene, "Audio and subtitles"); frames(scene, 20)
                for (label in listOf("Small", "Medium", "Large", "None", "Box", "Outline", "Shadow", "Bottom", "Raised", "High")) {
                    val pill = reveal(scene, label).boundsInRoot
                    val unmerged = scene.semanticsOwners.flatMap { flatten(it.unmergedRootSemanticsNode) }
                    val text = assertNotNull(unmerged.firstOrNull { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true && node.boundsInRoot.width > 0f
                    }, "No $label label at $width")
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts), "No layout for $label at $width")
                    val layout = layouts.single()
                    assertEquals(1, layout.lineCount, "$width: $label stays on one line")
                    assertFalse(layout.multiParagraph.didExceedMaxLines, "$width: $label is not cut")
                    assertFalse(layout.overflowsWidth(), "$width: $label overflows its width")
                    val textBounds = text.boundsInRoot
                    assertTrue(textBounds.left >= pill.left - 0.5f && textBounds.right <= pill.right + 0.5f &&
                        textBounds.top >= pill.top - 0.5f && textBounds.bottom <= pill.bottom + 0.5f,
                        "$width: $label text $textBounds must sit inside its pill $pill")
                    val leftRoom = textBounds.left - pill.left
                    val rightRoom = pill.right - textBounds.right
                    assertTrue(leftRoom >= 4f && rightRoom >= 4f,
                        "$width: $label keeps breathing room inside its pill (left=$leftRoom right=$rightRoom pill=$pill text=$textBounds)")
                }
            } finally { scene.close() }
        }
    }

    @Test fun thePhoneSheetShowsTheInlineSettingsVertically() {
        val scene = scene(390, 844, phone = true, audio = listOf(PlaybackTrack(1, "English · 5.1", true, "en")), subs = subtitles(3))
        try {
            frames(scene); click(scene, "Audio & subtitles"); frames(scene, 20)
            for (value in listOf("Default audio", "Subtitles", "Show subtitles", "Language", "Size", "Background", "Text colour", "Edge style", "Position",
                PLAYER_SETTINGS_LINK, "Always", "Default")) {
                assertTrue(shows(scene, value), "The phone sheet is missing \"$value\"")
            }
        } finally { scene.close() }
    }

    private val layouts = listOf(Window(390, 844, phone = true), Window(1280, 844, phone = false))

    private fun selected(scene: ImageComposeScene, value: String) = clickable(scene, value)?.config?.getOrNull(SemanticsProperties.Selected)

    @Test @Each("layouts") fun aSettingChangesInTheSameFrameAndSavesTheWholeProfile(window: Window) {
        val (width, height, phone) = window
        var preferences by mutableStateOf(styled.copy(subtitle_background_color = "#B3000000", preferred_audio_language = "ja"))
        val saved = mutableListOf<ProfilePreferences>()
        val scene = scene(width, height, phone, emptyList(), subtitles(3), { preferences }) { saved += it }
        try {
            frames(scene); click(scene, if (phone) "Audio & subtitles" else "Audio and subtitles"); frames(scene, 20)
            assertEquals(true, selected(scene, "Box"), "A box of any opacity is a box")
            fun choose(label: String, expected: ProfilePreferences) {
                assertTrue(clickable(scene, label)!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(scene, 1)
                assertEquals(true, selected(scene, label), "$label is chosen at once, the save still out")
                assertEquals(expected, saved.last())
                preferences = expected; frames(scene, 2)
            }
            choose("Shadow", preferences.copy(subtitle_edge_style = "shadow"))
            choose("High", preferences.copy(subtitle_lift = 20))
            choose("Text colour Green", preferences.copy(subtitle_text_color = "#B5EF98"))
            assertEquals("#B3000000", saved.last().subtitle_background_color, "The other settings leave an old box alone")
            assertTrue(shows(scene, "No shadow with a background here."))
            choose("None", preferences.copy(subtitle_background_color = "#00000000"))
            assertFalse(shows(scene, "No shadow with a background here."))
            choose("Box", preferences.copy(subtitle_background_color = "#B3000000"))
            choose("Large", preferences.copy(subtitle_font_scale = 1.25))
        } finally { scene.close() }
    }

    @Test fun aFailedInlineWriteShowsItsScopedReasonAndRetriesTheSameChoice() {
        val target = preferenceTarget(PLAYER_SETTINGS_TARGET)
        val reason = "Couldn't save this setting. Try again."
        val failed = PendingMutations().failed(target, WriteFailure(reason, FailureKind.NoAnswer))
        val retries = mutableListOf<MutationTarget>()
        val scene = uiScene(390, 1_200, Density(1f)) { ViptvTheme {
            CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(failed, retries::add)) {
                org.viptv.app.features.player.PlaybackTrackPicker(PlaybackTracks(), {}, {}, true, styled, {}, "#BF000000",
                    androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0))
            }
        } }
        try {
            scene.renderUntil { shows(scene, reason) && clickable(scene, "Retry") != null }
            assertTrue(clickable(scene, "Retry")!!.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf(target), retries)
        } finally { scene.close() }
    }

    @Test fun aRefusedSavePutsTheControlBack() {
        var preferences by mutableStateOf(styled)
        val scene = scene(1280, 800, phone = false, emptyList(), subtitles(3), { preferences }) { }
        try {
            frames(scene); click(scene, "Audio and subtitles"); frames(scene, 20)
            click(scene, "High"); frames(scene, 1)
            assertEquals(true, selected(scene, "High"))
            preferences = preferences.copy(subtitle_lift = 20); frames(scene, 2)
            preferences = styled.copy(); frames(scene, 2)
            assertEquals(false, selected(scene, "High"))
            assertEquals(true, selected(scene, "Bottom"))
        } finally { scene.close() }
    }

    @Test @Each("layouts") fun aServerWithoutEdgeStyleAndPositionShowsNeither(window: Window) {
        val (width, height, phone) = window
        val scene = scene(width, height, phone, emptyList(), subtitles(3), { ProfilePreferences() })
        try {
            frames(scene); click(scene, if (phone) "Audio & subtitles" else "Audio and subtitles"); frames(scene, 20)
            assertTrue(shows(scene, "Text colour"))
            listOf("Edge style", "Position", "Shadow", "High").forEach { assertFalse(shows(scene, it), it) }
        } finally { scene.close() }
    }

    @Test fun aPanelInAShortPlayerScrollsAsOne() {
        val audio = listOf(PlaybackTrack(1, "English · 5.1", true, "en"), PlaybackTrack(2, "Japanese · Stereo", false, "ja"))
        val scene = scene(1280, 460, phone = false, audio = audio, subs = subtitles(3, 4, 5))
        try {
            frames(scene); click(scene, "Audio and subtitles"); frames(scene, 20)
            val link = assertNotNull(clickable(scene, PLAYER_SETTINGS_LINK)).boundsInRoot
            assertTrue(link.top >= 0 && link.bottom <= 460, "The footer stays in the player: $link")
            val scrolling = nodes(scene).filter { it.config.contains(SemanticsActions.ScrollBy) &&
                it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { range -> range.maxValue() > 0 } == true }
            assertEquals(1, scrolling.size, "One scrolling area")
            assertTrue(scrolling.single().config[SemanticsActions.ScrollBy].action!!.invoke(0f, 5_000f)); frames(scene, 60)
            val lift = assertNotNull(clickable(scene, "High")).boundsInRoot
            assertTrue(lift.height >= 32f && lift.bottom <= link.top, "The last setting is reached: $lift above $link")
        } finally { scene.close() }
    }
}
