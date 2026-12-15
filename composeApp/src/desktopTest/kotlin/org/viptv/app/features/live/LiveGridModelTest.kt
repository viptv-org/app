package org.viptv.app.features.live

import kotlin.test.*

class LiveGridModelTest {
    private fun show(title: String, start: Int, end: Int) = LiveProgram(title, title, start, end)
    private fun spans(blocks: List<LiveGridBlock>) = blocks.map { block ->
        Triple((block as? LiveGridProgramme)?.program?.title ?: "Live", block.begin, block.end)
    }

    @Test fun aChannelWithoutAGuideIsOneLiveBlockAcrossTheRange() {
        assertEquals(listOf(Triple("Live", 0, 90)), spans(liveGridBlocks(emptyList(), 0, 90)))
    }

    @Test fun everyGapBeforeBetweenAndAfterProgrammesIsALiveBlock() {
        val blocks = liveGridBlocks(listOf(show("BBC Sport", 15, 30), show("Newsday", 40, 60)), 0, 90)
        assertEquals(listOf(Triple("Live", 0, 15), Triple("BBC Sport", 15, 30), Triple("Live", 30, 40), Triple("Newsday", 40, 60), Triple("Live", 60, 90)), spans(blocks))
    }

    @Test fun aGapUnderThreeMinutesIsAbsorbedByTheBlockBeforeAndKeepsTheGuideTimes() {
        val blocks = liveGridBlocks(listOf(show("The Floor", -30, 28), show("99 to Beat", 30, 90)), 0, 90)
        assertEquals(listOf(Triple("The Floor", 0, 30), Triple("99 to Beat", 30, 90)), spans(blocks))
        assertEquals(28, (blocks.first() as LiveGridProgramme).program.end)
    }

    @Test fun aShortGapAtTheStartIsAbsorbedByTheFirstProgramme() {
        assertEquals(listOf(Triple("News", 0, 90)), spans(liveGridBlocks(listOf(show("News", 2, 90)), 0, 90)))
    }

    @Test fun overlappingProgrammesNeverDrawOverEachOther() {
        val blocks = liveGridBlocks(listOf(show("A", 0, 40), show("B", 30, 60)), 0, 60)
        assertEquals(listOf(Triple("A", 0, 40), Triple("B", 40, 60)), spans(blocks))
    }

    @Test fun theRangeReachesTheFurthestProgrammeEndInWholeHalfHours() {
        assertEquals(150, liveGridLimit(listOf(emptyList(), listOf(show("A", 0, 30)))))
        assertEquals(180, liveGridLimit(listOf(listOf(show("PWHL", 30, 160)))))
    }

    @Test fun aSliverAtTheWindowEdgeGivesWayToItsNeighbour() {
        val blocks = liveGridBlocks(listOf(show("A", 0, 31), show("B", 31, 120)), 0, 120)
        assertEquals(listOf(Triple("B", 30, 180)), liveGridCells(blocks, 30).map { Triple((it.block as LiveGridProgramme).program.title, it.begin, it.end) })
    }

    @Test fun rightAndLeftMoveBetweenBlocksAndScrollTheWindow() {
        val blocks = liveGridBlocks(listOf(show("Outside the Fame", 0, 30), show("PWHL", 30, 180)), 0, 180)
        var focus = LiveGridFocus(minute = 24)
        focus = focus.right(blocks, 180)
        assertEquals(LiveGridFocus(minute = 30, window = 0), focus)
        focus = focus.right(blocks, 180)
        assertEquals(30, focus.window, "past the last block the window steps on")
        focus = focus.left(blocks)
        assertEquals(LiveGridFocus(minute = 0, window = 0), focus)
        assertTrue(focus.left(blocks).channel, "Left at the current half hour reaches the channel cell")
        assertEquals(LiveGridFocus(minute = 0, window = 0), focus.left(blocks).right(blocks, 180))
    }

    @Test fun rightScrollsUntilTheNextBlockIsReadable() {
        val blocks = liveGridBlocks(listOf(show("Long", 0, 149), show("Next", 149, 210)), 0, 210)
        val focus = LiveGridFocus(minute = 10).right(blocks, 210)
        assertEquals(30, focus.window); assertEquals(149, focus.minute)
    }

    @Test fun upAndDownKeepTheFocusedTime() {
        val focus = LiveGridFocus(row = 2, minute = 45, window = 30)
        assertEquals(LiveGridFocus(row = 3, minute = 45, window = 30), focus.vertical(10, 1))
        assertEquals(0, focus.vertical(10, -8).row)
        val row = liveGridBlocks(listOf(show("A", 0, 40), show("B", 40, 120)), 0, 120)
        assertEquals("B", ((focus.cell(row)!!.block) as LiveGridProgramme).program.title)
    }

    @Test fun theTopRowFollowsTheFocusedRow() {
        assertEquals(0, liveGridTop(0, 5, 8))
        assertEquals(1, liveGridTop(0, 8, 8))
        assertEquals(3, liveGridTop(5, 3, 8))
    }

    @Test fun guideFlagsAndEmptyEventSlotsAreRecognised() {
        assertEquals("Spectrum Sports 360" to "LIVE", liveProgrammeFlag("Spectrum Sports 360  ᴸᶦᵛᵉ"))
        assertEquals("Jeopardy!" to "NEW", liveProgrammeFlag("Jeopardy!  ᴺᵉʷ"))
        assertEquals("Newsday" to null, liveProgrammeFlag("Newsday"))
        assertEquals("Newsday" to "NEW", liveProgrammeFlag("Newsday", new = true))
        assertEquals("Spectrum Sports 360" to "LIVE", liveProgrammeFlag("Spectrum Sports 360  ᴸᶦᵛᵉ", new = true))
        assertTrue(liveEmptyEventSlot("(FLSP 517) |  (2098-12-31 08:04:22)"))
        assertTrue(liveEmptyEventSlot("NFL 05:"))
        assertFalse(liveEmptyEventSlot("NESN"))
    }
}
