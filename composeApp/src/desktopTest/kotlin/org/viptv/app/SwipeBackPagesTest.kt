package org.viptv.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.LocalPlatformContext
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.cast.*
import org.viptv.app.components.LocalKeyboardInsets
import org.viptv.app.components.PageBackTag
import org.viptv.app.connection.*
import org.viptv.app.features.settings.licenceSection
import org.viptv.app.features.settings.passkeysSection
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class, DelicateCoilApi::class)
@TestTimeout(300)
@RunWith(CaseRunner::class)
class SwipeBackPagesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private class Size(val name: String, val width: Int, val height: Int)
    private val phone = Size("phone", 390, 844)
    private val tablet = Size("tablet", 1180, 820)

    private enum class Control { Everywhere, OnPhones, Nowhere }

    private class Visit(val name: String, val start: ApplicationState, val root: Boolean = false, val control: Control = Control.Everywhere,
        val open: Shell.() -> Unit = {})

    private data class Place(val screen: Screen, val navBack: List<Screen>, val settingsPage: SettingsPage?, val parentTitles: Boolean,
        val returnsToPlayer: Boolean, val managingProfiles: Boolean, val setup: ProfileSetupStep?, val signInCode: Boolean,
        val playerSources: Boolean, val householdPin: Boolean, val castExpanded: Boolean, val headings: List<String>)

    private val profiles = listOf(Profile("1", "Ana", null), Profile("2", "Ben", null, locked = true))
    private fun at(screen: Screen, vararg history: Screen) = ApplicationState(screen = screen, navBack = history.map { BackEntry(it) },
        selectedProfile = "1", profiles = profiles, localMode = true, home = PreviewData.home, preferences = PreferencesSnapshot())
    private fun accountPage(section: String) = at(Screen.Settings, Screen.Home).copy(localMode = false, settingsPage = SettingsPage(section, subpage = true))
    private fun playing() = at(Screen.Player, Screen.Movies).copy(sourceTitle = PreviewData.playerTitle, sources = PreviewData.sources,
        playingSource = PreviewData.sources.first(), playerReturn = Screen.Movies, detailReturnScreen = Screen.Movies)

    private fun visits(screen: Screen): List<Visit> = when (screen) {
        Screen.Connect -> listOf(
            Visit("sign-in", ApplicationState(), root = true),
            Visit("starting", ApplicationState(starting = true), root = true),
            Visit("the create account form", ApplicationState()) { click("Create account") },
            Visit("the sign-in code", ApplicationState(signInCode = SignInCodeState("viewer"))),
        )
        Screen.RecoveryCodes -> listOf(Visit("recovery codes", ApplicationState(screen = screen, recoveryKit = RecoveryKit(listOf("fixture"), recovered = false)), root = true))
        Screen.Profiles -> listOf(
            Visit("the first profile choice", at(screen).copy(selectedProfile = null), root = true),
            Visit("switching profile", at(screen, Screen.Home, Screen.Live), control = Control.OnPhones),
            Visit("Manage profiles", at(screen, Screen.Home).copy(managingProfiles = true), control = Control.OnPhones),
            Visit("a new profile's picture", at(screen, Screen.Home).copy(
                profileSetup = ProfileSetup(ProfileSetupPurpose.AddProfile, "Sam", ProfileSetupStep.Avatar))),
        )
        Screen.ProfilePin -> listOf(Visit("a profile's PIN", at(screen, Screen.Home).copy(profileToOpen = "2")))
        Screen.ProfileEdit -> listOf(Visit("the profile editor", at(screen, Screen.Home).copy(profileToEdit = "2", managingProfiles = true)))
        Screen.Home -> listOf(
            Visit("Home", at(screen), root = true),
            Visit("Home with pages behind it", at(screen, Screen.Movies, Screen.Live), root = true),
            Visit("the TV controls over Home", at(screen)) { castToTheTv() },
        )
        Screen.Details -> listOf(Visit("Details", at(screen, Screen.Movies).copy(detail = PreviewData.detail, detailReturnScreen = Screen.Movies)))
        Screen.Sources -> listOf(
            Visit("Sources over Details", at(screen, Screen.Movies).copy(detail = PreviewData.detail, detailReturnScreen = Screen.Movies,
                sourceReturnScreen = Screen.Details, sourceTitle = PreviewData.detail.item, sources = PreviewData.sources)),
            Visit("Sources over Continue Watching", at(screen, Screen.Home).copy(detailReturnScreen = Screen.ContinueWatching,
                sourceReturnScreen = Screen.ContinueWatching, sourceTitle = PreviewData.playerTitle, sources = PreviewData.sources)),
        )
        Screen.Player -> listOf(
            Visit("the player", playing()),
            Visit("the player's sources", playing().copy(playerSources = true)),
        )
        Screen.Settings -> listOf(
            Visit("Settings", at(screen, Screen.Home, Screen.Calendar), control = Control.OnPhones),
            Visit("a Settings page", at(screen, Screen.Home).copy(settingsPage = SettingsPage("Add-ons", subpage = true)), control = Control.OnPhones),
            Visit("the licences inside About", at(screen, Screen.Home).copy(settingsPage = SettingsPage(licenceSection, subpage = true))),
            Visit("the password page inside Account", accountPage("Password")),
            Visit("the passkeys inside Account", accountPage(passkeysSection), control = Control.OnPhones),
            Visit("a saved recovery code inside Account", accountPage(newRecoveryCodeSection).copy(
                newRecoveryCode = NewRecoveryCode(RecoveryKit(listOf("fixture"), recovered = false), saved = true)), control = Control.OnPhones),
            Visit("Parental Titles", at(screen, Screen.Home).copy(settingsPage = SettingsPage("Profile", subpage = true),
                parentTitles = ParentTitlesState("2", "Ben")), control = Control.OnPhones),
            Visit("Settings opened from the player", playing().copy(screen = screen, settingsReturnsToPlayer = true,
                settingsEntrySection = PLAYER_SETTINGS_SECTION)),
        )
        Screen.History -> listOf(
            Visit("History", at(screen, Screen.Home, Screen.Library), control = Control.OnPhones),
            Visit("History's Clear dialog", at(screen, Screen.Home).copy(history = PreviewData.history)) { click { it == "Clear" || it == "Clear history" } },
        )
        Screen.Library -> listOf(
            Visit("My List", at(screen, Screen.Home, Screen.Calendar), control = Control.Nowhere),
            Visit("a dialog over My List", at(screen, Screen.Home).copy(householdPinTitle = "Change this profile")),
        )
        Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime, Screen.Calendar, Screen.Search, Screen.Live, Screen.ContinueWatching, Screen.Downloads ->
            listOf(Visit(screen.name, at(screen, Screen.Home, Screen.Settings), control = Control.Nowhere),
                Visit("${screen.name} with nothing behind it", at(screen), control = Control.Nowhere))
    }

    private inner class Shell(size: Size, private val visit: Visit) : AutoCloseable {
        private val clock = ControllerClock()
        private val remote = RemoteConnection("https://watch.example", NoSession, clock.server { respond("{}", HttpStatusCode.NotFound) }, browserMode = true)
        val controller = ApplicationController(clock.scope, NoSession).also {
            if (!visit.start.localMode && visit.start.selectedProfile != null) it.connection = remote
            it.mutable.value = visit.start
        }
        val edge = EdgeSwipe()
        val keyboard = mutableIntStateOf(0)
        private val softwareKeyboard = object : SoftwareKeyboardController {
            override fun show() = Unit
            override fun hide() { keyboard.intValue = 0 }
        }
        private var previousLoader: ImageLoader? = null
        private var appLoader: ImageLoader? = null
        private var frame = 0L
        val scene = uiScene(size.width, size.height, Density(1f)) {
            val context = LocalPlatformContext.current
            remember { previousLoader = SingletonImageLoader.get(context); SingletonImageLoader.reset() }
            SystemBackInput(edge)
            CompositionLocalProvider(LocalKeyboardInsets provides WindowInsets(bottom = keyboard.intValue),
                LocalSoftwareKeyboardController provides softwareKeyboard) {
                SwipeBackApp(controller, manageControllerLifecycle = false)
            }
            appLoader = SingletonImageLoader.get(context)
        }

        init { frames(30); visit.open(this); frames(30) }

        fun frames(count: Int) = repeat(count) {
            clock.pass(FRAME)
            scene.renderSettlingFrame(frame++ * FRAME_NANOS, it, count)
        }
        fun until(what: () -> String, condition: () -> Boolean) { frame = scene.renderUntil(clock, from = frame, what = what, condition = condition) }
        fun nodes() = scene.semanticsNodes()
        private fun labels(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun click(label: String) = click { it == label }
        fun click(match: (String) -> Boolean) {
            var control: SemanticsNode? = null
            until({ "a control to open ${visit.name} among ${nodes().flatMap(::labels).distinct()}" }) {
                control = nodes().lastOrNull { it.config.contains(SemanticsActions.OnClick) && labels(it).any(match) }
                control != null
            }
            press(control!!)
        }
        fun press(control: SemanticsNode) = assertTrue(control.config[SemanticsActions.OnClick].action!!.invoke())
        fun castToTheTv() {
            controller.cast.attach(object : CastSender by NoCastSender {
                override val link = MutableStateFlow<CastLink>(CastLink.Connected(CastDevice("Living Room TV")))
            })
            clock.settle()
            assertTrue(controller.cast.cast(CastTarget(PreviewData.playerTitle)))
        }
        fun place(): Place {
            val state = controller.state.value
            return Place(state.screen, state.navBack.map { it.screen }, state.settingsPage, state.parentTitles != null, state.settingsReturnsToPlayer,
                state.managingProfiles, state.profileSetup?.step, state.signInCode != null, state.playerSources, state.householdPinTitle != null,
                controller.cast.state.value.expanded, shownHeadings())
        }
        private fun shownHeadings() = nodes().flatMap(::labels).filter { it in headings }.distinct().sorted()

        fun backControl(): SemanticsNode? {
            val clickable = nodes().filter { it.config.contains(SemanticsActions.OnClick) }
            return backLabels.firstNotNullOfOrNull { label -> clickable.lastOrNull { label in labels(it) } }
                ?: clickable.lastOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == PageBackTag }
        }
        fun afterBack(back: Shell.() -> Unit): Place {
            val before = place()
            back()
            until({ "Back to leave $before" }) { place() != before }
            frames(30)
            return place()
        }
        override fun close() {
            scene.close(); clock.close(); remote.close()
            appLoader?.shutdown(); previousLoader?.let { SingletonImageLoader.setUnsafe(it) }
        }
    }

    private val headings = setOf("Welcome back", "Clear history?")
    private val backLabels = listOf("Cancel", "Back to sign in", "Close", "Close details (Esc)", "Back")

    private fun <T> shell(size: Size, visit: Visit, block: Shell.() -> T): T = Shell(size, visit).use { it.block() }
    private fun every(root: Boolean) = Screen.entries.flatMap(::visits).filter { it.root == root }

    private fun check(size: Size, visits: List<Visit>, check: (Visit) -> Unit) {
        val failures = visits.mapNotNull { visit -> runCatching { check(visit) }.exceptionOrNull()?.let { "${size.name}, ${visit.name}: ${it.message}" } }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private val pages = every(root = false).map { it.name }

    private fun aSwipeIsThePagesBack(size: Size, page: String) {
        val visit = every(root = false).single { it.name == page }
        val expected = shell(size, visit) {
            val control = backControl()
            val drawn = visit.control == Control.Everywhere || visit.control == Control.OnPhones && size === phone
            assertEquals(drawn, control != null, "the page draws its own Back")
            afterBack { if (control != null) press(control) else controller.navigateBack() }
        }
        shell(size, visit) {
            until({ "the page taking the edge" }) { edge.takesTheEdge }
            val before = place()
            edge.swipe(finished = false) { frames(1) }
            frames(30)
            assertEquals(before, place(), "a swipe that was let go moved the page")
            assertEquals(expected, afterBack { edge.swipe { frames(1) } })
        }
    }

    @Test @Each("pages") fun onAPhoneASwipeDoesWhatEachPagesBackControlDoes(page: String) = aSwipeIsThePagesBack(phone, page)
    @Test @Each("pages") fun onATabletASwipeDoesWhatEachPagesBackControlDoes(page: String) = aSwipeIsThePagesBack(tablet, page)

    @Test fun aRootPageLeavesTheEdgeAlone() = listOf(phone, tablet).forEach { size ->
        check(size, every(root = true)) { visit ->
            shell(size, visit) { assertFalse(edge.takesTheEdge, "a swipe has nowhere to go here") }
        }
    }

    @Test fun aSwipeHidesTheKeyboardBeforeItLeavesThePage() = shell(phone, Visit("Search", at(Screen.Search, Screen.Home, Screen.Live))) {
        keyboard.intValue = 336; frames(30)
        val before = place()
        edge.swipe { frames(1) }
        until({ "the keyboard hiding" }) { keyboard.intValue == 0 }
        frames(30)
        assertEquals(before, place(), "the swipe that hid the keyboard also left the page")
        assertEquals(Screen.Live, afterBack { edge.swipe { frames(1) } }.screen)
    }

    @Test fun thePlayersTimelineStartsClearOfTheEdge() = listOf(phone, tablet).forEach { size ->
        shell(size, Visit("the player", playing())) {
            val sliders = nodes().filter { it.config.contains(SemanticsActions.SetProgress) }
            assertTrue(sliders.isNotEmpty(), "${size.name}: the player shows no timeline")
            for (slider in sliders) assertTrue(slider.boundsInWindow.left >= EDGE_ZONE,
                "${size.name}: ${slider.semanticsLabel()} starts at ${slider.boundsInWindow.left}, inside the swipe's edge")
        }
    }

    private object NoSession : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private companion object { const val EDGE_ZONE = 24f }
}
