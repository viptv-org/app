package org.viptv.app

import org.viptv.app.state.StartupSignals
import org.viptv.app.state.StartupStage
import org.viptv.app.state.startupProgress
import kotlin.test.*

class StartupProgressTest {
    @Test fun noStartInFlightDrawsNothing() {
        assertNull(startupProgress(null, StartupSignals()))
        assertNull(startupProgress(null, StartupSignals(discovering = true)).let { startupProgress(it, StartupSignals()) })
    }

    @Test fun theFirstFrameOfThisPlaybackEndsTheOpeningScreenForGood() {
        val buffering = assertNotNull(startupProgress(null, StartupSignals(buffering = true)))
        assertNull(startupProgress(buffering, StartupSignals(opening = true, buffering = true, presented = true)))
        assertNull(startupProgress(null, StartupSignals(discovering = true, opening = true, presented = true)))
    }

    @Test fun eachStageHoldsAtItsOwnFloorUntilTheNextOneArrives() {
        val discovery = assertNotNull(startupProgress(null, StartupSignals(discovering = true)))
        assertEquals(StartupStage.Discovery, discovery.stage)
        assertEquals(0f, discovery.fill)

        val opening = assertNotNull(startupProgress(discovery, StartupSignals(opening = true)))
        assertEquals(StartupStage.Opening, opening.stage)
        assertTrue(opening.fill > discovery.fill)

        val buffering = assertNotNull(startupProgress(opening, StartupSignals(buffering = true)))
        assertEquals(StartupStage.Buffering, buffering.stage)
        assertTrue(buffering.fill > opening.fill)
    }

    @Test fun theBufferedShareMovesTheFillAndNeverBackwards() {
        val start = assertNotNull(startupProgress(null, StartupSignals(buffering = true)))
        val quarter = assertNotNull(startupProgress(start, StartupSignals(buffering = true, bufferedFraction = 0.25f)))
        val all = assertNotNull(startupProgress(quarter, StartupSignals(buffering = true, bufferedFraction = 1f)))
        assertTrue(quarter.fill > start.fill)
        assertTrue(all.fill > quarter.fill)
        assertEquals(1f, all.fill)

        val regressed = assertNotNull(startupProgress(all, StartupSignals(buffering = true, bufferedFraction = 0.1f)))
        assertEquals(all.fill, regressed.fill, "a renderer that refills the cache never pulls the art back down")
    }

    @Test fun anEarlierStageNeverPullsTheArtBackDown() {
        val buffering = assertNotNull(startupProgress(null, StartupSignals(buffering = true, bufferedFraction = 1f)))
        val reopened = assertNotNull(startupProgress(buffering, StartupSignals(opening = true)))
        assertEquals(StartupStage.Buffering, reopened.stage)
        assertEquals(1f, reopened.fill)
    }

    @Test fun theLineUnderTheArtIsTheStagesOwn() {
        assertEquals("Loading title details…", assertNotNull(startupProgress(null, StartupSignals(resolvingDetails = true, discovering = true))).status)
        assertEquals("Tuning channel…", assertNotNull(startupProgress(null, StartupSignals(discovering = true, live = true))).status)
        assertEquals("Finding sources", assertNotNull(startupProgress(null, StartupSignals(discovering = true))).status)
        assertEquals("Checking sources (3 found)…", assertNotNull(startupProgress(null, StartupSignals(discovering = true, sourcesArrived = true, sourceCount = 3))).status)
        assertEquals("Still checking sources", assertNotNull(startupProgress(null, StartupSignals(discovering = true, sourcesArrived = true))).status)
        assertEquals("Opening Torrentio 1080p…", assertNotNull(startupProgress(null, StartupSignals(opening = true, openingStage = "Opening Torrentio 1080p…"))).status)
        assertEquals("Opening stream…", assertNotNull(startupProgress(null, StartupSignals(opening = true))).status)
        assertEquals("Buffering…", assertNotNull(startupProgress(null, StartupSignals(buffering = true))).status)
    }

    @Test fun theOpeningStageNamesTheSourceUnlessTheRuntimeReportsItsOwnStage() {
        assertEquals("Opening Torrentio 1080p…", assertNotNull(startupProgress(null,
            StartupSignals(opening = true, sourceLabel = "Torrentio 1080p"))).status)
        assertEquals("Fetching metadata…", assertNotNull(startupProgress(null,
            StartupSignals(opening = true, sourceLabel = "Torrentio 1080p", openingStage = "Fetching metadata…"))).status)
    }

    @Test fun aMeasuredShareIsClampedToTheStage() {
        val negative = assertNotNull(startupProgress(null, StartupSignals(buffering = true, bufferedFraction = -2f)))
        val over = assertNotNull(startupProgress(null, StartupSignals(buffering = true, bufferedFraction = 8f)))
        assertEquals(0.66f, (negative.fill * 100).toInt() / 100f)
        assertEquals(1f, over.fill)
    }
}