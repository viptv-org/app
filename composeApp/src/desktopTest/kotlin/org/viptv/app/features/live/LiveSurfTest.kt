package org.viptv.app.features.live

import androidx.compose.ui.input.key.Key
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LiveProgram
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal fun surfChannel(number: Long, name: String = "Channel $number", group: String? = "Sports", displayName: String? = null) = LiveSurfChannel(
    LiveChannel("ch-$number", "conn", Card(MediaIdentity("ch-$number", "channel", emptyList()), provider_id = "conn", title = name, badges = emptyList()), group_name = group,
        display_name = displayName),
    number)

internal val surfRing = listOf(surfChannel(3625, "CBS News", "News")) + (3626L..3630L).map { surfChannel(it) } +
    listOf(surfChannel(3760, "Anchorage Local", "Anchorage, AK"), surfChannel(3778, "NESN"))

@OptIn(ExperimentalCoroutinesApi::class)
class LiveSurfTest {
    private class Rig(scope: TestScope) {
        val tuned = mutableListOf<Long>()
        val opened = mutableListOf<Long>()
        val surf = LiveSurf(scope, openSources = { opened += it.number }) { tuned += it.number }
    }

    private fun TestScope.rig(from: Long = 3625, ring: List<LiveSurfChannel> = surfRing): Rig = Rig(this).also { it.surf.start(ring, "ch-$from") }

    @Test fun theSurfNameIsTheDisplayNameWithTheRawTitleAsFallback() {
        assertEquals("ESPN+ 145 · Bethesda vs. Sacramento State", surfChannel(145, "US (ESPN+ 145) | Bethesda vs. Sacramento State Dec 09 10:00PM ET",
            displayName = "ESPN+ 145 · Bethesda vs. Sacramento State").name)
        assertEquals("FloSports 802", surfChannel(802, "FloSports 802").name)
        assertEquals("FloSports 802", surfChannel(802, "FloSports 802", displayName = "  ").name)
    }

    @Test fun fiveQuickChannelUpsShowFiveBannersAndOpenOneStreamForTheFifth() = runTest {
        val rig = rig()
        val shown = mutableListOf<Long>()
        repeat(5) {
            rig.surf.key(Key.ChannelUp, dpad = false)
            shown += rig.surf.view.shown!!.number
            assertTrue(rig.surf.view.banner)
            advanceTimeBy(SurfSettleMillis - 100)
        }
        assertEquals(listOf(3626L, 3627, 3628, 3629, 3630), shown)
        assertEquals(emptyList(), rig.tuned)
        advanceTimeBy(101); runCurrent()
        assertEquals(listOf(3630L), rig.tuned)
        assertEquals(3630, rig.surf.playing!!.number)
        rig.surf.stop()
    }

    @Test fun surfingSettlesAfter400msWithoutAKey() = runTest {
        val rig = rig()
        rig.surf.step(1)
        advanceTimeBy(SurfSettleMillis - 1); runCurrent()
        assertEquals(emptyList(), rig.tuned)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(3626L), rig.tuned)
        rig.surf.stop()
    }

    @Test fun surfingWrapsAtBothEnds() = runTest {
        val rig = rig(3625)
        rig.surf.key(Key.DirectionDown, dpad = true)
        assertEquals(3778, rig.surf.view.shown!!.number)
        rig.surf.key(Key.DirectionUp, dpad = true)
        rig.surf.key(Key.DirectionUp, dpad = true)
        assertEquals(3626, rig.surf.view.shown!!.number)
        advanceTimeBy(SurfSettleMillis); runCurrent()
        assertEquals(listOf(3626L), rig.tuned)
        rig.surf.stop()
    }

    @Test fun dpadSurfsOnlyWithoutAnOverlay() = runTest {
        val rig = rig()
        assertFalse(rig.surf.key(Key.DirectionUp, dpad = false))
        assertFalse(rig.surf.key(Key.DirectionLeft, dpad = false))
        assertEquals(3625, rig.surf.view.shown!!.number)
        rig.surf.stop()
    }

    @Test fun leftReturnsToTheLastChannel() = runTest {
        val rig = rig(3625)
        rig.surf.digit(3); rig.surf.digit(7); rig.surf.digit(7); rig.surf.digit(8)
        assertEquals(listOf(3778L), rig.tuned)
        assertEquals("CBS News", rig.surf.view.last!!.name)
        assertTrue(rig.surf.key(Key.DirectionLeft, dpad = true))
        assertEquals(listOf(3778L, 3625), rig.tuned)
        assertEquals(3625, rig.surf.view.shown!!.number)
        assertEquals(3778, rig.surf.view.last!!.number)
        assertEquals("NESN", rig.surf.view.last!!.name)
        rig.surf.key(Key.LastChannel, dpad = false)
        assertEquals(listOf(3778L, 3625, 3778), rig.tuned)
        rig.surf.stop()
    }

    @Test fun leftWithoutALastChannelFallsThrough() = runTest {
        val rig = rig()
        assertFalse(rig.surf.key(Key.DirectionLeft, dpad = true))
        rig.surf.stop()
    }

    @Test fun recentsKeepTheLastTwentyChannels() = runTest {
        val many = (1L..30L).map { surfChannel(it) }
        val tuned = mutableListOf<Long>()
        val surf = LiveSurf(this) { tuned += it.number }
        surf.start(many, "ch-1")
        repeat(29) { surf.step(1); advanceTimeBy(SurfSettleMillis); runCurrent() }
        assertEquals(20, surf.recents.size)
        assertEquals((30L downTo 11L).toList(), surf.recents.map { it.number })
        surf.stop()
    }

    @Test fun bannerHidesFourSecondsAfterTheLastKey() = runTest {
        val rig = rig()
        assertTrue(rig.surf.view.banner)
        advanceTimeBy(BannerVisibleMillis - 500); runCurrent()
        rig.surf.step(1)
        advanceTimeBy(BannerVisibleMillis - 1); runCurrent()
        assertTrue(rig.surf.view.banner)
        advanceTimeBy(1); runCurrent()
        assertFalse(rig.surf.view.banner)
        assertTrue(rig.surf.ok())
        assertTrue(rig.surf.view.banner)
        assertFalse(rig.surf.ok(), "OK on a shown banner falls through to the player controls")
        rig.surf.stop()
    }

    @Test fun numberEntryShowsTheChannelItWouldTuneAndTunesAtTheFourthDigit() = runTest {
        val rig = rig()
        rig.surf.digit(3); rig.surf.digit(7); rig.surf.digit(7)
        assertEquals("377", rig.surf.view.entry!!.digits)
        assertNull(rig.surf.view.entry!!.match)
        assertEquals(emptyList(), rig.tuned)
        rig.surf.digit(8)
        assertEquals(listOf(3778L), rig.tuned)
        assertNull(rig.surf.view.entry)
        assertEquals("NESN", rig.surf.view.shown!!.name)
        rig.surf.stop()
    }

    @Test fun numberEntryTunes1500msAfterTheLastDigit() = runTest {
        val rig = rig(ring = surfRing + surfChannel(376))
        rig.surf.digit(3); advanceTimeBy(1_000); rig.surf.digit(7); rig.surf.digit(6)
        advanceTimeBy(NumberEntryMillis - 1); runCurrent()
        assertEquals(emptyList(), rig.tuned)
        advanceTimeBy(1); runCurrent()
        assertEquals(listOf(376L), rig.tuned)
        rig.surf.stop()
    }

    @Test fun okTunesTheEnteredNumberAtOnce() = runTest {
        val rig = rig(ring = surfRing + surfChannel(376))
        rig.surf.entryKey(Key.Three); rig.surf.entryKey(Key.Six); rig.surf.entryKey(Key.Two); rig.surf.entryKey(Key.Seven)
        assertEquals(listOf(3627L), rig.tuned)
        rig.surf.entryKey(Key.NumPad3); rig.surf.entryKey(Key.NumPad7); rig.surf.entryKey(Key.NumPad6)
        assertTrue(rig.surf.entryKey(Key.Enter))
        assertEquals(listOf(3627L, 376), rig.tuned)
        rig.surf.stop()
    }

    @Test fun aNumberWithNoChannelTunesNothing() = runTest {
        val rig = rig()
        repeat(4) { rig.surf.digit(9) }
        val entry = rig.surf.view.entry!!
        assertEquals("9999", entry.digits)
        assertNull(entry.match)
        assertTrue(entry.submitted)
        advanceTimeBy(NumberEntryMillis); runCurrent()
        assertNull(rig.surf.view.entry)
        assertEquals(emptyList(), rig.tuned)
        rig.surf.stop()
    }

    @Test fun aNumberPastTheLoadedChannelsSearchesTheRestBeforeSayingNoChannel() = runTest {
        val tuned = mutableListOf<Long>()
        val pages = ArrayDeque(listOf(listOf(surfChannel(4000).channel.copy(number = 4000)), listOf(surfChannel(4210).channel.copy(number = 4210))))
        val surf = LiveSurf(this, more = { kotlinx.coroutines.delay(100); pages.removeFirstOrNull() }) { tuned += it.number }
        surf.start(surfRing, "ch-3625", complete = false)
        surf.digit(4); surf.digit(2); surf.digit(1); surf.digit(0)
        val searching = surf.view.entry!!
        assertTrue(searching.searching)
        assertNull(searching.match)
        assertFalse(searching.submitted)
        advanceTimeBy(250); runCurrent()
        assertEquals(listOf(4210L), tuned)
        assertNull(surf.view.entry)
        repeat(4) { surf.digit(9) }
        advanceTimeBy(150); runCurrent()
        assertTrue(surf.view.entry!!.submitted, "once every page is loaded a missing number says No channel")
        assertEquals(listOf(4210L), tuned)
        surf.stop()
    }

    @Test fun aNumberThatOnlyPrefixesAChannelTunesNothing() = runTest {
        val rig = rig()
        rig.surf.digit(3); rig.surf.digit(7); rig.surf.digit(7)
        advanceTimeBy(NumberEntryMillis); runCurrent()
        val entry = rig.surf.view.entry!!
        assertEquals("377", entry.digits)
        assertNull(entry.match)
        assertTrue(entry.submitted)
        rig.surf.digit(5)
        assertTrue(rig.surf.entryKey(Key.Enter))
        assertEquals("5", rig.surf.view.entry!!.digits)
        assertNull(rig.surf.view.entry!!.match)
        advanceTimeBy(NumberEntryMillis); runCurrent()
        assertNull(rig.surf.view.entry)
        assertEquals(emptyList(), rig.tuned)
        rig.surf.stop()
    }

    @Test fun backClearsTheEntry() = runTest {
        val rig = rig()
        rig.surf.digit(3); rig.surf.digit(7)
        assertTrue(rig.surf.entryKey(Key.Back))
        assertNull(rig.surf.view.entry)
        advanceTimeBy(NumberEntryMillis * 2); runCurrent()
        assertEquals(emptyList(), rig.tuned)
        assertFalse(rig.surf.entryKey(Key.Back), "Back with no entry reaches the player")
        rig.surf.stop()
    }

    @Test fun surfingClosesAnOpenEntry() = runTest {
        val rig = rig()
        rig.surf.digit(3)
        rig.surf.step(1)
        assertNull(rig.surf.view.entry)
        advanceTimeBy(NumberEntryMillis); runCurrent()
        assertEquals(listOf(3626L), rig.tuned)
        rig.surf.stop()
    }

    @Test fun stopCancelsAPendingTune() = runTest {
        val rig = rig()
        rig.surf.step(1)
        rig.surf.stop()
        advanceTimeBy(SurfSettleMillis * 2); runCurrent()
        assertEquals(emptyList(), rig.tuned)
        assertNull(rig.surf.playing)
    }

    @Test fun anUnplayableChannelKeepsTheBannerAndSurfingContinuesFromIt() = runTest {
        val rig = rig()
        rig.surf.step(1); advanceTimeBy(SurfSettleMillis); runCurrent()
        rig.surf.unplayable("ch-3626")
        assertEquals("ch-3626", rig.surf.view.unplayable)
        assertEquals(3626, rig.surf.view.shown!!.number)
        assertTrue(rig.surf.view.banner)
        assertTrue(rig.surf.owns(surfRing.first().channel.card), "the player keeps the surf overlay over the stream still playing")
        rig.surf.key(Key.ChannelUp, dpad = false)
        assertEquals(3627, rig.surf.view.shown!!.number)
        assertEquals(3625, rig.surf.view.last!!.number, "Last names the stream still playing, not the channel that failed")
        advanceTimeBy(SurfSettleMillis); runCurrent()
        assertEquals(listOf(3626L, 3627), rig.tuned)
        assertNull(rig.surf.view.unplayable)
        assertEquals(3625, rig.surf.view.last!!.number)
        rig.surf.stop()
    }

    @Test fun okOnAnUnplayableBannerOpensItsSources() = runTest {
        val rig = rig()
        rig.surf.step(1); advanceTimeBy(SurfSettleMillis); runCurrent()
        rig.surf.unplayable("ch-3626")
        assertTrue(rig.surf.ok())
        assertEquals(listOf(3626L), rig.opened)
        rig.surf.stop()
    }

    @Test fun lastAfterAnUnplayableChannelReturnsToTheStreamStillPlaying() = runTest {
        val rig = rig()
        rig.surf.step(1); advanceTimeBy(SurfSettleMillis); runCurrent()
        rig.surf.unplayable("ch-3626")
        assertTrue(rig.surf.last())
        assertEquals(3625, rig.surf.playing!!.number)
        assertEquals(listOf(3626L, 3625), rig.tuned)
        assertNull(rig.surf.view.unplayable)
        rig.surf.stop()
    }

    @Test fun aLateFailureForAChannelAlreadyLeftIsIgnored() = runTest {
        val rig = rig()
        rig.surf.step(1); advanceTimeBy(SurfSettleMillis); runCurrent()
        rig.surf.step(1); advanceTimeBy(SurfSettleMillis); runCurrent()
        rig.surf.unplayable("ch-3626")
        assertNull(rig.surf.view.unplayable)
        rig.surf.stop()
    }

    private fun program(id: String, startMinute: Long, endMinute: Long) = LiveProgram(id, id, start_millis = startMinute * 60_000, end_millis = endMinute * 60_000)

    @Test fun bannerProgrammeIsTheOneOnNowWithTheNextOne() {
        val now = liveBannerNow(listOf(program("a", 0, 30), program("b", 30, 60)), 25 * 60_000)
        assertEquals("a", now.program!!.id)
        assertEquals(30 * 60_000L, now.endMillis)
        assertEquals("b", now.next!!.id)
    }

    @Test fun aGapUnderThreeMinutesKeepsTheProgrammeBeforeIt() {
        val now = liveBannerNow(listOf(program("a", 0, 28), program("b", 30, 60)), 29 * 60_000)
        assertEquals("a", now.program!!.id)
        assertEquals(30 * 60_000L, now.endMillis)
        assertEquals("b", now.next!!.id)
    }

    @Test fun aLongerGapIsLiveWithTheNextProgramme() {
        val now = liveBannerNow(listOf(program("a", 0, 20), program("b", 30, 60)), 25 * 60_000)
        assertNull(now.program)
        assertEquals("b", now.next!!.id)
    }

    @Test fun noGuideIsLiveWithNothingNext() {
        val now = liveBannerNow(emptyList(), 25 * 60_000)
        assertNull(now.program)
        assertNull(now.next)
    }
}
