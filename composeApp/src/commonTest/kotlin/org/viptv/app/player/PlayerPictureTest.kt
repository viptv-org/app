package org.viptv.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

internal class FakePictureWindow(override var possible: Boolean = true) : PictureWindow {
    private var events: PictureWindowEvents? = null
    val system get() = assertNotNull(events)
    var starts = 0
    var stops = 0
    var opensOnLeaving = false
    var skips = true
    var showing = false
        private set

    override fun observe(events: PictureWindowEvents) { this.events = events }
    override fun start() { starts++ }
    override fun stop() { stops++ }
    override fun arrange(opensOnLeaving: Boolean, skips: Boolean) { this.opensOnLeaving = opensOnLeaving; this.skips = skips }

    fun allow(possible: Boolean) { this.possible = possible; system.changed() }
    fun opens() { system.opening(); showing = true; system.opened() }
    fun closes() { showing = false; system.closed() }
    fun restores(): Boolean = system.restoring().also { closes() }
}

class PlayerPictureTest {
    private class Phone(playing: Boolean = true, supported: Boolean = true) {
        val window = FakePictureWindow()
        val signal = FakeExternalSignal()
        val captionsAway = mutableListOf<Boolean>()
        val timers = mutableListOf<() -> Unit>()
        var closedByViewer = 0
        var open = true
        var playing = playing
        val picture = PlayerPicture(window.takeIf { supported }, playing = { this.playing }, closedByViewer = { closedByViewer++ },
            later = { _, block -> timers += block })

        init { source(signal) }

        fun source(signal: FakeExternalSignal, skips: Boolean = true) {
            picture.open(signal, skips) { captionsAway += it }
            picture.sourceReady()
        }
        fun leaves() = picture.enteredBackground()
        fun comesToFront() { picture.enteringForeground(); picture.becameActive() }
        fun secondPasses() { timers.toList().also { timers.clear() }.forEach { it() } }
        fun tv(on: Boolean) = signal.change(on)
        fun leavesIntoTheWindow() { leaves(); window.opens() }
        fun closesPlayer() { open = false; picture.leave() }
        fun nextEpisode() {
            picture.close(signal)
            source(FakeExternalSignal())
        }
    }

    private class Case(val name: String, val place: PicturePlace, val pauses: Boolean = false, val stops: Int = 0, val steps: Phone.() -> Unit)

    private val cases = listOf(
        Case("the player opens", PicturePlace.Player) { },
        Case("the button opens the window", PicturePlace.Window) { picture.toggle(); window.opens() },
        Case("leaving opens the window after the app left", PicturePlace.Window) { leaves(); window.opens() },
        Case("leaving opens the window before the app left", PicturePlace.Window) { window.system.opening(); leaves(); window.system.opened() },
        Case("leaving waits a moment for the window", PicturePlace.Player) { leaves() },
        Case("leaving without a window keeps the sound", PicturePlace.SoundOnly) { leaves(); secondPasses() },
        Case("leaving while paused keeps nothing waiting", PicturePlace.SoundOnly) { playing = false; leaves() },
        Case("leaving before the window is possible", PicturePlace.SoundOnly) { window.allow(false); leaves() },
        Case("a window that fails to open", PicturePlace.SoundOnly) { leaves(); window.system.opening(); window.system.failed() },
        Case("the window stays open when the moment is over", PicturePlace.Window) { leavesIntoTheWindow(); secondPasses() },
        Case("the restore button", PicturePlace.Player) { leavesIntoTheWindow(); picture.enteringForeground(); assertTrue(window.restores()); picture.becameActive() },
        Case("opening the app", PicturePlace.Player, stops = 1) { leavesIntoTheWindow(); comesToFront(); window.closes() },
        Case("the player's button closes the window", PicturePlace.Player, stops = 1) { picture.toggle(); window.opens(); picture.toggle(); window.closes() },
        Case("the viewer closes the window outside the app", PicturePlace.SoundOnly, pauses = true) { leavesIntoTheWindow(); window.closes() },
        Case("the viewer closes the window over the app", PicturePlace.Player, pauses = true) { picture.toggle(); window.opens(); window.closes() },
        Case("the next episode keeps the window", PicturePlace.Window) { leavesIntoTheWindow(); nextEpisode() },
        Case("AirPlay takes over the window", PicturePlace.Tv, stops = 1) { leavesIntoTheWindow(); tv(true); window.closes() },
        Case("the window closes before AirPlay says it took over", PicturePlace.Tv, stops = 1) { leavesIntoTheWindow(); signal.active = true; window.closes() },
        Case("AirPlay starts while the window opens", PicturePlace.Tv, stops = 2) { picture.toggle(); window.system.opening(); tv(true); window.system.opened(); window.closes() },
        Case("leaving while the TV plays", PicturePlace.Tv) { tv(true); leaves(); secondPasses() },
        Case("AirPlay ends outside the app", PicturePlace.SoundOnly) { tv(true); leaves(); tv(false) },
        Case("AirPlay ends in the app", PicturePlace.Player) { tv(true); tv(false) },
        Case("the player closes with the window open", PicturePlace.Player, stops = 1) { picture.toggle(); window.opens(); closesPlayer(); window.closes() },
        Case("the player closes outside the app", PicturePlace.SoundOnly, stops = 1) { leavesIntoTheWindow(); closesPlayer(); window.closes() },
        Case("nothing is left to play", PicturePlace.Player, stops = 1) { picture.toggle(); window.opens(); picture.endWindow(); window.closes() },
        Case("a window that opens after the player closed", PicturePlace.SoundOnly, stops = 1) { leaves(); closesPlayer(); window.opens(); window.closes() },
    )

    @Test fun everyStepLeavesThePictureInOnePlace() {
        for (case in cases) with(Phone()) {
            case.steps(this)
            assertEquals(case.place, picture.place, case.name)
            assertEquals(if (case.pauses) 1 else 0, closedByViewer, "${case.name}: pauses")
            assertEquals(case.stops, window.stops, "${case.name}: stops")
            if (open) assertEquals(picture.elsewhere, captionsAway.last(), "${case.name}: the picture's own captions")
            assertEquals(case.place == PicturePlace.Window, picture.on, "${case.name}: the button")
        }
    }

    @Test fun theButtonAnswersAtOnceAndTakesItBackWhenNoWindowOpens() = with(Phone()) {
        picture.toggle()
        assertTrue(picture.on)
        assertEquals(PicturePlace.Player, picture.place)
        secondPasses()
        assertFalse(picture.on)

        picture.toggle()
        window.system.opening()
        window.system.failed()
        assertFalse(picture.on)
        assertTrue(picture.enabled)
    }

    @Test fun aSecondPressBeforeTheWindowOpensClosesItAgain() = with(Phone()) {
        picture.toggle()
        picture.toggle()
        assertFalse(picture.on)
        window.opens()
        assertFalse(picture.on)
        assertEquals(1, window.stops)
        assertFalse(picture.enabled, "The window is on its way out")
        window.closes()
        assertEquals(0, closedByViewer)

        picture.toggle()
        picture.toggle()
        secondPasses()
        leavesIntoTheWindow()
        assertEquals(1, window.stops, "An old press doesn't close a window that opens later")
    }

    @Test fun aSecondPressWhileTheWindowOpensClosesItOnceItIsOpen() = with(Phone()) {
        picture.toggle()
        window.system.opening()
        picture.toggle()
        assertEquals(1, window.stops)
        window.system.opened()
        assertEquals(2, window.stops, "The system ignores the first stop")
    }

    @Test fun theButtonWaitsForThePictureAndForTheTv() = with(Phone()) {
        window.allow(false)
        assertFalse(picture.enabled)
        picture.toggle()
        assertEquals(0, window.starts)
        window.allow(true)
        assertTrue(picture.enabled)
        tv(true)
        assertFalse(picture.enabled)
        picture.toggle()
        assertEquals(0, window.starts)
        tv(false)
        assertTrue(picture.enabled)
    }

    @Test fun leavingOpensTheWindowOnlyWhileThePlayerIsOpenAndNoTvPlays() {
        val phone = Phone()
        assertTrue(phone.window.opensOnLeaving)
        phone.tv(true)
        assertFalse(phone.window.opensOnLeaving)
        phone.tv(false)
        assertTrue(phone.window.opensOnLeaving)
        phone.picture.leave()
        assertFalse(phone.window.opensOnLeaving)
    }

    @Test fun liveHasNoSkipsInTheWindow() = with(Phone()) {
        assertTrue(window.skips)
        source(FakeExternalSignal(), skips = false)
        assertFalse(window.skips)
    }

    @Test fun theCaptionsFollowThePictureOnceEachWay() = with(Phone()) {
        assertEquals(listOf(false), captionsAway)
        leavesIntoTheWindow()
        tv(true)
        window.closes()
        assertEquals(listOf(false, true), captionsAway, "From the window to the TV nothing changes")
        tv(false)
        assertEquals(listOf(false, true, false), captionsAway)
    }

    @Test fun theNextEpisodeStartsWithTheCaptionsOfTheWindow() = with(Phone()) {
        leavesIntoTheWindow()
        captionsAway.clear()
        nextEpisode()
        assertEquals(listOf(true), captionsAway)
        comesToFront()
        window.closes()
        assertEquals(listOf(true, false), captionsAway)
    }

    @Test fun aClosedPlayerForgetsTheWindowAtOnceAndTheNextOneStartsClean() = with(Phone()) {
        picture.toggle()
        window.opens()
        picture.leave()
        assertEquals(PicturePlace.Player, picture.place)
        assertFalse(picture.on)
        source(FakeExternalSignal())
        window.closes()
        assertEquals(0, closedByViewer)
        picture.toggle()
        window.opens()
        assertEquals(PicturePlace.Window, picture.place)
        window.closes()
        assertEquals(1, closedByViewer)
    }

    @Test fun leavingAgainWithTheWindowOpenKeepsIt() = with(Phone()) {
        picture.toggle()
        window.opens()
        picture.becameActive()
        assertEquals(0, window.stops, "Closing a system panel is not a return to the app")
        leaves()
        secondPasses()
        assertEquals(PicturePlace.Window, picture.place)
    }

    @Test fun aWindowClosedOutsideTheAppStaysDismissedUntilTheViewerActs() {
        val ways = listOf<Pair<String, Phone.() -> Unit>>("comes back" to { comesToFront() }, "presses play" to { picture.resume() },
            "opens a window" to { window.opens() }, "leaves the player" to { closesPlayer() })
        for ((name, acts) in ways) with(Phone()) {
            leavesIntoTheWindow()
            assertFalse(picture.dismissed, name)
            window.closes()
            assertTrue(picture.dismissed, name)
            nextEpisode()
            assertTrue(picture.dismissed, name)
            acts()
            assertFalse(picture.dismissed, name)
        }
        with(Phone()) {
            picture.toggle()
            window.opens()
            window.closes()
            assertFalse(picture.dismissed, "Closed over the app, the next title may start in the player")
        }
    }

    @Test fun aDeviceWithoutPictureInPictureOffersNoButton() = with(Phone(supported = false)) {
        assertFalse(picture.offered)
        assertFalse(picture.enabled)
        leaves()
        assertEquals(PicturePlace.SoundOnly, picture.place)
    }
}
