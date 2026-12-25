@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.RefreshCw
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.cast.CastEvent
import org.viptv.app.components.UserInputRoot
import org.viptv.app.connection.AccountAccess
import org.viptv.app.connection.BrowseQuery
import org.viptv.app.connection.DiscoveryCatalog
import org.viptv.app.connection.DiscoveryControls
import org.viptv.app.connection.FeatureAvailability
import org.viptv.app.connection.defaultLibraryQuery
import org.viptv.app.features.calendar.CalendarDay
import org.viptv.app.features.player.PhoneEndStyle
import org.viptv.app.features.player.PhoneFailureStyle
import org.viptv.app.features.player.PlaybackEndPanel
import org.viptv.app.features.player.PlayerFailureAction
import org.viptv.app.features.player.PlayerFailurePage
import org.viptv.app.features.player.StillWatchingPrompt
import org.viptv.app.features.player.chooseSourceAction
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Choice
import org.viptv.engine.wire.ControlKind
import org.viptv.engine.wire.HomeSnapshot
import org.viptv.engine.wire.LibrarySnapshot
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.QueryControl
import org.viptv.engine.wire.QueryValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
class PhoneMessagesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private open class Says(val name: String, val texts: List<String>, val buttons: List<String>)
    private class Message(name: String, val screen: Screen, texts: List<String>, buttons: List<String>, val state: (ApplicationState) -> ApplicationState) : Says(name, texts, buttons)
    private class PlayerMessage(name: String, texts: List<String>, buttons: List<String>, val page: @Composable (WindowInsets) -> Unit) : Says(name, texts, buttons)

    private val trouble = "The server took too long to answer. Check the connection and try again."
    private val scope = PreviewData.home.scope
    private val available = FeatureAvailability("Available")
    private fun choices(vararg names: String) = names.map { Choice(it.lowercase(), it) }
    private val genre = QueryControl("genre", "Genre", ControlKind.SINGLECHOICE, false, choices("Action", "Comedy"))
    private val controls = DiscoveryControls("preview", listOf("movie"), listOf(genre),
        catalogs = listOf(DiscoveryCatalog("top", "Popular films", "movie", controls = listOf(genre)), DiscoveryCatalog("new", "New films", "movie")),
        discovery = available, search = available, filters = available, calendar = available)
    private val week = (1..7).map { CalendarDay("day-$it", "Mon", "$it", "Monday $it", "Dec $it") }
    private val noConnections = LivePage(channels = emptyList(), groups = emptyList(), connections = emptyList(), complete = true, availability = Availability.NEEDSCONFIGURATION)

    private val messages = listOf(
        Message("Live's set-up page", Screen.Live, listOf("LIVE TV", "Live TV isn't set up yet.", "Add an IPTV connection"), listOf("Set up live TV", "Add-ons")) {
            it.copy(accountAccess = AccountAccess("owner", true), livePage = noConnections) },
        Message("Live's set-up page for a member", Screen.Live, listOf("LIVE TV", "Live TV isn't set up yet.", "Add an IPTV connection", "Only the household owner"), emptyList()) {
            it.copy(accountAccess = AccountAccess("member", true), livePage = noConnections) },
        Message("Home failed", Screen.Home, listOf("Couldn’t load Home", "The server took"), listOf("Try again")) { it.copy(home = null, error = trouble) },
        Message("Home without catalogs", Screen.Home, listOf("No catalogs are available.", "Add or enable"), listOf("Open settings")) {
            it.copy(home = HomeSnapshot(scope, 1, rows = emptyList(), complete = true)) },
        Message("Movies failed", Screen.Movies, listOf("Couldn’t load", "The server took"), listOf("Try again", "Choose another catalog")) {
            it.copy(browseControls = controls, browseQuery = BrowseQuery("movie", catalog = "top"), browseFor = Screen.Movies, error = trouble) },
        Message("Movies filtered to nothing", Screen.Movies, listOf("Nothing matches these filters"), listOf("Choose another catalog")) {
            it.copy(browseControls = controls, browseFor = Screen.Movies, browseQuery = BrowseQuery("movie", catalog = "top", genre = "action",
                values = listOf(QueryValue("genre", listOf("action"))))) },
        Message("an empty calendar", Screen.Calendar, listOf("Nothing is scheduled in these dates."), listOf("Manage integrations")) {
            it.copy(calendarAvailable = true, calendarDays = week) },
        Message("the calendar without series", Screen.Calendar, listOf("The calendar needs series in My List."), listOf("Manage integrations")) {
            it.copy(calendarAvailable = false, calendarDays = week) },
        Message("the calendar failed", Screen.Calendar, listOf("Couldn’t load the calendar", "The server took"), listOf("Try again")) {
            it.copy(calendarDays = week, error = trouble) },
        Message("an empty My List", Screen.Library, listOf("Your list is empty.", "Add titles"), listOf("Browse Home")) {
            it.copy(libraryPage = LibrarySnapshot(scope, 1, defaultLibraryQuery(), emptyList(), complete = true, availability = Availability.AVAILABLE), error = null) },
        Message("My List failed", Screen.Library, listOf("Couldn’t load My List", "The server took"), listOf("Try again")) { it.copy(error = trouble) },
        Message("an empty Continue Watching", Screen.ContinueWatching, listOf("Nothing in progress", "Titles you start"), listOf("Browse Home")) {
            it.copy(continueWatchingRead = ContinueWatchingRead(list = ContinueWatchingList(it.selectedProfile!!, emptyList(), null)), continueWatchingError = null) },
        Message("Continue Watching failed", Screen.ContinueWatching, listOf("Couldn’t load Continue Watching", "The server took"), listOf("Try again")) {
            it.copy(continueWatchingError = trouble) },
        Message("a title that can't load", Screen.Details, listOf("This title couldn’t load", "The server took"), listOf("Try again", "Go back")) {
            it.copy(detail = null, detailFailure = trouble, error = trouble, playTapTitle = PreviewData.hero, detailRetryable = true) },
        Message("a search that failed", Screen.Search, listOf("The server took"), listOf("Try again")) { it.copy(searchTerm = "harbour", error = trouble) },
        Message("a search without results", Screen.Search, listOf("No matching titles"), emptyList()) { it.copy(searchTerm = "harbour") },
        Message("an empty History", Screen.History, listOf("Nothing watched yet."), emptyList()) { it.copy(history = emptyList()) },
        Message("no downloads", Screen.Downloads, listOf("No downloads yet", "Download episodes"), listOf("Browse")) { it },
        Message("a start that failed", Screen.Connect, listOf("The server took"), listOf("Try again", "Change server")) {
            it.copy(startupRetryable = true, error = trouble, selectedProfile = null) },
    )

    private val show = "Monster: The Jeffrey Dahmer Story"
    private val again = PlayerFailureAction("Try again", Lucide.RefreshCw) {}
    private val playerMessages = listOf(
        PlayerMessage("a source that stopped", listOf("This source stopped working", "The server took"), listOf("Try again", "Choose another source")) { bars ->
            PlayerFailurePage(PhoneFailureStyle, "This source stopped working", description = trouble, primary = again, choose = chooseSourceAction {}, back = {},
                title = PreviewData.playerNextEpisode, insets = bars) },
        PlayerMessage("the end of a film", listOf("Finished watching", show, "Season 1"), listOf("Replay", "Back to details", "More like this")) { bars ->
            PlaybackEndPanel(PhoneEndStyle, PreviewData.playerTitle.copy(title = show, subtitle = "Season 1, episode 2"), {}, {}, {}, bars) },
        PlayerMessage("still watching", listOf("Are you still watching", "Up next"), listOf("Continue watching", "Back to the show")) { bars ->
            StillWatchingPrompt(show, PreviewData.playerNextEpisode, {}, {}, bars) },
    )

    private val names = (messages + playerMessages).map { it.name }

    private fun NoticeStage.show(message: Message, textSize: Float, casting: Boolean) {
        castMessageGone()
        open(Screen.Settings, textSize)
        open(message.screen, textSize)
        repeat(2) {
            controller.mutable.value = message.state(controller.state.value)
            frames(10)
        }
        if (casting) { cast(true); castHears(CastEvent.FirstFrame(null)) }
        frames(20)
        nodes().scrollers().forEach { it.config[SemanticsActions.ScrollBy].action!!.invoke(0f, -it.range()!!.value()) }
        frames(40)
    }

    private val SemanticsNode.at get() = Rect(positionInRoot, Size(size.width.toFloat(), size.height.toFloat()))
    private fun SemanticsNode.words() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private fun SemanticsNode.says(): List<String> = words() + children.flatMap { it.says() }
    private fun SemanticsNode.lines(): TextLayoutResult? = mutableListOf<TextLayoutResult>()
        .also { config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.firstOrNull()
    private fun TextLayoutResult.cut() = multiParagraph.didExceedMaxLines || (0 until lineCount).any {
        isLineEllipsized(it) || getLineBottom(it) > size.height + 1 || getLineRight(it) - getLineLeft(it) > size.width + 1 }
    private fun SemanticsNode.range() = config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
    private fun List<SemanticsNode>.scrollers() = filter { (it.range()?.maxValue?.invoke() ?: 0f) > 0f && it.config.getOrNull(SemanticsActions.ScrollBy) != null }

    private fun outOfReach(message: Says, bars: Float, nodes: () -> List<SemanticsNode>, frames: (Int) -> Unit): List<String> {
        fun Rect.clear(node: SemanticsNode) = top >= node.boundsInRoot.top - 1 && bottom <= minOf(bars, node.boundsInRoot.bottom) + 1
        fun Rect.fillsTheRoom(node: SemanticsNode) = top <= node.boundsInRoot.top && bottom >= bars - 1
        val problems = mutableSetOf<String>()
        val waiting = (message.texts + message.buttons).toMutableSet()
        val linesLeft = mutableMapOf<String, MutableSet<Int>>()
        fun look() {
            val now = nodes()
            for (text in message.texts) {
                val node = now.firstOrNull { it.words().any { words -> words.startsWith(text) } } ?: continue
                val lines = node.lines() ?: continue
                if (lines.cut()) problems += "\"$text\" is cut"
                val unseen = linesLeft.getOrPut(text) { (0 until lines.lineCount).toMutableSet() }
                unseen.removeAll { line -> node.at.run { Rect(left, top + lines.getLineTop(line), right, top + lines.getLineBottom(line)) }.clear(node) }
                if (unseen.isEmpty()) waiting -= text
            }
            for (button in message.buttons) now.filter { it.config.getOrNull(SemanticsActions.OnClick) != null && button in it.says() }.forEach { node ->
                if ((listOf(node) + node.children).any { it.lines()?.cut() == true }) problems += "the label \"$button\" is cut"
                if (node.at.height >= 20 && (node.at.clear(node) || node.at.fillsTheRoom(node))) waiting -= button
            }
        }
        look()
        while (waiting.isNotEmpty()) {
            val page = nodes().scrollers().firstOrNull { it.range()!!.run { value() < maxValue() } } ?: break
            page.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 24f)
            frames(8)
            look()
        }
        return problems.toList() + waiting.map { "\"$it\" is out of reach above $bars" }
    }

    private fun canBeAnswered(name: String, phone: String) {
        val layout = NoticeLayout.named(phone)
        val broken = mutableListOf<String>()
        messages.find { it.name == name }?.let { message ->
            NoticeStage(layout, deterministicImages).use { stage ->
                for (size in layout.textSizes) for (casting in listOf(false, true)) with(stage) {
                    show(message, size, casting)
                    val bars = castMiniBounds()?.top ?: layout.tabBar(message.screen)?.top?.takeIf { message.screen != Screen.Connect } ?: (layout.height - layout.bottom).toFloat()
                    outOfReach(message, bars, ::nodes, ::frames).mapTo(broken) { "text $size${if (casting) " while casting" else ""}: $it" }
                }
            }
        }
        playerMessages.find { it.name == name }?.let { message ->
            for (size in layout.textSizes) {
                val scene = uiScene(layout.width, layout.height, Density(1f, size)) {
                    ViptvTheme(false) { UserInputRoot({}) { Box(Modifier.fillMaxSize()) { message.page(layout.bars) } } }
                }
                try {
                    var frame = 0L
                    fun frames(count: Int) = repeat(count) { scene.renderFrame(frame++ * FRAME_NANOS) }
                    frames(30)
                    outOfReach(message, (layout.height - layout.bottom).toFloat(), { scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }.filter { it.layoutInfo.isPlaced } }, ::frames)
                        .mapTo(broken) { "text $size: $it" }
                } finally { scene.close() }
            }
        }
        assertTrue(broken.isEmpty(), broken.joinToString("\n", "$name on $phone\n"))
    }

    @Test @Each("names") fun everyMessageCanBeReadAndAnsweredOnAPhone(name: String) = canBeAnswered(name, "phone-390")
    @Test @Each("names") fun everyMessageCanBeReadAndAnsweredOnASmallPhone(name: String) = canBeAnswered(name, "phone-360")
    @Test @Each("names") fun everyMessageCanBeReadAndAnsweredOnAPhoneOnItsSide(name: String) = canBeAnswered(name, "phone-landscape")
    @Test @Each("names") fun everyMessageCanBeReadAndAnsweredOnASmallPhoneOnItsSide(name: String) = canBeAnswered(name, "phone-landscape-small")

    @Test fun livesHeadlineShowsWholeBeforeAnythingScrolls() {
        val setUp = messages.first()
        for (phone in listOf("phone-390", "phone-360")) NoticeStage(NoticeLayout.named(phone), deterministicImages).use { stage ->
            for (size in stage.layout.textSizes) with(stage) {
                show(setUp, size, casting = true)
                val headline = nodes().first { "Live TV isn't set up yet." in it.words() }.at
                assertTrue(headline.bottom <= castMiniBounds()!!.top, "$phone at text $size: the headline ends at ${headline.bottom}, the mini player starts at ${castMiniBounds()}")
            }
        }
    }

    @Test fun aMessageThatFitsDoesNotScroll() = NoticeStage(NoticeLayout.named("phone-390"), deterministicImages).use { stage ->
        val scrolls = messages.filter { message -> stage.show(message, 1f, casting = false); stage.nodes().scrollers().isNotEmpty() }.map { it.name }
        assertEquals(emptyList(), scrolls)
    }
}
