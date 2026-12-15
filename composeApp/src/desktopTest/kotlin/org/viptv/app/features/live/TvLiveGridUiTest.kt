package org.viptv.app.features.live

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.viptv.app.DeterministicImageLoaderRule
import org.viptv.app.Surfaces
import org.viptv.app.UiThreadRule
import org.viptv.app.renderUntil
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*
import androidx.compose.ui.InternalComposeUiApi

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TvLiveGridUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private fun channel(id: String, number: String, name: String, detail: String, vararg programs: LiveProgram, displayName: String? = null) =
        LiveChannel(Card(MediaIdentity(id, "live", emptyList()), provider_id = "xtream:1", title = name, badges = emptyList()),
            number = number, category = detail, programs = programs.toList(), id = id, displayName = displayName)

    private val rows = listOf(
        channel("cbs", "3625", "US (CBS 3625) | CBS News", "News", LiveProgram("daily", "The Daily Report", -30, 30), LiveProgram("evening", "CBS Evening News", 30, 60),
            displayName = "CBS News"),
        channel("msg", "3760", "MSG Sportsnet 2", "Sports", displayName = " "),
        channel("nesn", "3778", "NESN", "PWHL Boston", LiveProgram("fame", "Outside the Fame", 0, 30),
            LiveProgram("pwhl", "PWHL Hockey : Seattle Torrent at San Jose Sea Lions", 30, 180, flag = "LIVE")),
        channel("slot", "8221", "FloSports 517", "FloSports event").copy(emptySlot = true),
    )

    private class Run(val scene: ImageComposeScene, val watched: MutableList<String>, val asked: MutableList<List<String>>)

    private var favourites = mutableListOf<String>()

    private var recentAsked = 0

    private fun run(recent: List<String> = emptyList(), recentChannels: List<LiveChannel> = emptyList(), check: Run.() -> Unit) {
        val watched = mutableListOf<String>(); val asked = mutableListOf<List<String>>()
        val scene = Surfaces.tv.scene(deterministicImages) {
            ViptvTheme(true) { CompositionLocalProvider(LocalLiveClock provides LiveClock(1_796_869_800_000, 1_796_871_240_000)) {
                Box(Modifier.fillMaxSize()) {
                    TvLiveScreen(rows, 24, { watched += it.id }, favoritesFilter = {}, favoriteChanged = { favourites += it.id }, recent = recent,
                        recentChannels = recentChannels, recentWanted = { recentAsked++ }, guidesWanted = { asked += it.map(LiveChannel::id) })
                }
            } }
        }
        try {
            scene.renderUntil(what = "the guide") { texts(scene).contains("Channel") }
            scene.renderUntil(what = "the grid's focus") { nodes(scene).any { it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.getOrNull(SemanticsProperties.ContentDescription) != null } }
            Run(scene, watched, asked).check() } finally { scene.close() }
    }

    private fun Run.press(key: Key) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        scene.render().close()
    }

    private fun Run.click(label: String) = nodes(scene).first { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } &&
        it.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick) }
        .config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!.invoke()
    private fun focusedDescription(scene: ImageComposeScene) = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
        .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.joinToString(" ")
    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun texts(scene: ImageComposeScene) = nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
    private fun focusedTexts(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { owner ->
        flatten(owner.unmergedRootSemanticsNode).filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
            .flatMap(::flatten).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
    }

    @Test fun everyRowFillsTheWindowWithProgrammesAndLiveBlocks() = run {
        val texts = texts(scene)
        assertTrue("Outside the Fame" in texts && "PWHL Hockey : Seattle Torrent at San Jose Sea Lions" in texts, "$texts")
        assertTrue("LIVE" in texts, "the guide's live flag follows the title")
        assertTrue("Live" in texts && "Sports" in texts, "a row without a guide is a Live block with its detail line")
        assertTrue("Nothing scheduled" in texts, "an empty event slot says so without the dot")
        assertTrue(texts.none { it.contains("Program information unavailable") })
        assertTrue(texts.containsAll(listOf("Group: All", "Favourites")), "$texts")
    }

    @Test fun rowsShowTheServerDisplayNameAndFallBackToTheRawTitle() = run {
        val texts = texts(scene)
        assertTrue("CBS News" in texts && texts.none { it.contains("US (CBS 3625)") }, "the display name replaces the raw title: $texts")
        assertTrue("NESN" in texts && "MSG Sportsnet 2" in texts, "a missing or blank display name falls back to the raw title: $texts")
    }

    @Test fun eachKeyShowsItsResultInTheNextFrame() = run {
        assertTrue(texts(scene).contains("The Daily Report"))
        press(Key.DirectionDown); press(Key.DirectionDown)
        assertTrue(texts(scene).any { it.endsWith("6 min left") }, "Down lands on NESN's on-now block at the kept time: ${texts(scene)}")
        press(Key.DirectionRight)
        assertTrue(texts(scene).none { it.endsWith("6 min left") } && focusedDescription(scene).contains("PWHL Hockey"), "Right moves to the next block")
        press(Key.DirectionLeft); press(Key.DirectionLeft); press(Key.Enter)
        assertEquals(listOf("nesn"), watched, "Left at the current half hour reaches the channel cell, where OK tunes")
        press(Key.DirectionRight); press(Key.Enter)
        assertEquals(listOf("nesn", "nesn"), watched, "OK on the on-now block tunes")
        press(Key.DirectionRight); press(Key.Enter)
        assertEquals(2, watched.size, "OK on a later programme selects it instead of tuning")
        assertTrue("Watch" in focusedTexts(scene), "OK on a later programme moves focus to Watch: ${focusedTexts(scene)}")
        press(Key.Enter)
        assertEquals(listOf("nesn", "nesn", "nesn"), watched, "the next OK tunes that channel")
    }

    @Test fun theUnguidedRowIsOneFocusableLiveBlock() = run {
        press(Key.DirectionDown)
        assertTrue("MSG Sportsnet 2" in texts(scene).filter { it == "MSG Sportsnet 2" }, "the panel names the channel")
        press(Key.Enter)
        assertEquals(listOf("msg"), watched, "OK on a Live block tunes the channel")
    }

    @Test fun thePanelFollowsTheFocusedRow() = run {
        press(Key.DirectionDown)
        assertTrue("3760 · MSG Sportsnet 2" in texts(scene), "the panel names the focused channel: ${texts(scene)}")
        press(Key.DirectionDown); press(Key.DirectionDown)
        assertTrue("8221 · FloSports 517" in texts(scene), "the panel follows the row: ${texts(scene)}")
    }

    @Test fun menuFavouritesTheFocusedChannel() = run {
        press(Key.DirectionDown); press(Key.Menu)
        assertEquals(listOf("msg"), favourites)
    }

    @Test fun theGuideOpensOnTheChannelJustWatched() = run(recent = listOf("nesn")) {
        assertTrue(texts(scene).contains("Outside the Fame") && texts(scene).any { it.endsWith("6 min left") }, "${texts(scene)}")
    }

    @Test fun recentListsStoredChannelsBeyondTheLoadedPageNewestFirst() = run(recent = listOf("far", "cbs", "gone"),
        recentChannels = listOf(channel("far", "9001", "Far Away TV", "Elsewhere"))) {
        assertEquals(0, recentAsked)
        click("Group: All")
        scene.renderUntil(what = "the Group list") { texts(scene).contains("Recent") }
        click("Recent")
        scene.renderUntil(what = "the Recent rows") { texts(scene).contains("Far Away TV") && !texts(scene).contains("NESN") }
        assertEquals(1, recentAsked, "choosing Recent asks for the stored channels missing from the page")
        val shown = texts(scene)
        assertTrue(shown.indexOf("Far Away TV") < shown.indexOf("CBS News"), "newest first: $shown")
        assertFalse(shown.contains("MSG Sportsnet 2"), "$shown")
    }

    @Test fun guidesLoadOnceForTheRowsAroundTheViewWhenScrollingSettles() = run {
        scene.renderUntil(what = "a guide request") { asked.isNotEmpty() }
        assertEquals(listOf(listOf("cbs", "msg", "nesn", "slot")), asked)
    }

    @Test fun scrollingLoadsTheNewlyVisibleRowsInOneBatch() {
        val rows = List(40) { index ->
            channel("c$index", "${index + 1}", "Channel $index", "News", LiveProgram("p$index", "Programme $index", 0, 180))
        }
        val asked = mutableListOf<List<String>>()
        var frame = 0L
        val scene = Surfaces.tv.scene(deterministicImages) {
            ViptvTheme(true) { CompositionLocalProvider(LocalLiveClock provides LiveClock(1_796_869_800_000, 1_796_871_240_000)) {
                Box(Modifier.fillMaxSize()) { TvLiveScreen(rows, 24, {}, guidesWanted = { asked += it.map(LiveChannel::id) }) }
            } }
        }
        try {
            frame = scene.renderUntil(from = frame, what = "the first guide window") { asked.isNotEmpty() }
            val first = asked.first()
            assertTrue(first.size > 1 && first.first() == "c0", "the visible rows load together, not only channel 0: $first")
            frame = scene.renderUntil(from = frame, what = "the TV grid focus") {
                nodes(scene).any { it.config.getOrNull(SemanticsProperties.Focused) == true && it.config.getOrNull(SemanticsProperties.ContentDescription) != null }
            }
            repeat(2) {
                scene.sendKeyEvent(KeyEvent(Key.ChannelDown, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.ChannelDown, KeyEventType.KeyUp))
                repeat(4) { scene.render(frame++ * 16_666_667L).close() }
            }
            frame = scene.renderUntil(from = frame, what = "the scrolled guide window") { asked.size > 1 }
            val scrolled = asked.last()
            assertTrue(scrolled.first() != "c0", "scrolling asks for the newly visible rows: $scrolled")
            assertTrue(scrolled.size > 1, "the scrolled window loads as one batch: $scrolled")
        } finally { scene.close() }
    }
}
