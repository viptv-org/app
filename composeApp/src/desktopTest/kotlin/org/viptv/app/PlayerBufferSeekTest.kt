package org.viptv.app

import kotlin.test.*
import org.viptv.app.features.player.*
import org.viptv.app.player.*

class PlayerBufferSeekTest {
    private fun state() = TvPlayerState(PlaybackInput("lease", "https://media.example/movie.mp4",
        positionMillis = 60_000, durationMillis = 300_000), emptyList(), TvPlayerScene.Controls)

    @Test fun bufferingAfterPresentationDoesNotReturnToInitialStartup() {
        val state = state()
        assertFalse(state.hasPresented)
        state.observe(PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        state.observe(PlayerFact.Status("Playing"))
        state.observe(PlayerFact.Status("Buffering"))
        assertTrue(state.buffering)
        assertTrue(state.hasPresented)
        assertEquals(60_000, state.position)
    }

    @Test fun slowStartWithStalledClockIsNotUndecodable() {
        val state = state()
        state.observe(PlayerFact.Status("Buffering"))
        repeat(30) { state.checkFirstFrame() }
        assertFalse(state.undecodable)
        state.observe(PlayerFact.Status("Playing"))
        repeat(5) { state.observe(PlayerFact.Progress(60_000L + (it + 1) * 1000, 300_000)); state.checkFirstFrame() }
        assertFalse(state.undecodable)
        state.observe(PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        repeat(10) { state.observe(PlayerFact.Progress(70_000L + it * 1000, 300_000)); state.checkFirstFrame() }
        assertFalse(state.undecodable)
    }

    @Test fun runningClockWithoutAFrameIsUndecodableUntilAFrameArrives() {
        val state = state()
        state.observe(PlayerFact.Status("Playing"))
        repeat(6) { state.observe(PlayerFact.Progress(60_000L + (it + 1) * 1000, 300_000)); state.checkFirstFrame() }
        assertTrue(state.undecodable)
        state.observe(PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        assertFalse(state.undecodable)
    }

    @Test fun committedSeekKeepsTargetWhileDecoderReportsItsResetPosition() {
        val state = state()
        var command: PlayerCommand? = null
        state.scrub = 180_000
        state.commit { command = it }
        assertEquals(PlayerCommand.Seek(180_000), command)
        assertNull(state.scrub)
        state.observe(PlayerFact.Progress(0, null))
        assertEquals(180_000, state.position)
        assertEquals(300_000, state.duration)
        state.observe(PlayerFact.Progress(180_100, 300_000))
        assertEquals(180_100, state.position)
    }

    @Test fun mediaKeysSkipAheadTenSecondsInVod() {
        val state = state()
        var command: PlayerCommand? = null
        state.skip(MediaSkipMillis) { command = it }
        assertEquals(PlayerCommand.Seek(70_000), command)
        assertEquals(70_000, state.position)
        assertNull(state.scrub)
    }

    @Test fun mediaKeysSkipBackTenSecondsInVod() {
        val state = state()
        var command: PlayerCommand? = null
        state.skip(-MediaSkipMillis) { command = it }
        assertEquals(PlayerCommand.Seek(50_000), command)
        assertEquals(50_000, state.position)
    }

    @Test fun mediaKeysDoNotSeekLive() {
        val state = TvPlayerState(PlaybackInput("live", "https://media.example/live.m3u8", live = true,
            positionMillis = 60_000, durationMillis = 300_000), emptyList(), TvPlayerScene.Controls)
        var command: PlayerCommand? = null
        state.skip(MediaSkipMillis) { command = it }
        assertNull(command)
        assertEquals(60_000, state.position)
    }

    @Test fun aGatewaySkipStaysInsideTheListedLengthEvenWhenTheMediaGoesOn() {
        for (reopens in listOf(true, false)) {
            val input = PlaybackInput("lease", "https://media.example/index.m3u8", positionMillis = 295_000, durationMillis = 300_000,
                remoteSeek = { _: Long -> }.takeIf { reopens })
            val state = TvPlayerState(input, emptyList(), TvPlayerScene.Controls)
            input.length.buffered(360_000)
            state.observe(input.observed(PlayerFact.Progress(295_500, 300_000)))
            assertNull(state.duration)
            var command: PlayerCommand? = null
            state.skip(MediaSkipMillis) { command = it }
            assertEquals(PlayerCommand.Seek(if (reopens) 300_000 else 305_500), command)
        }
    }

    @Test fun aStepAheadPastTheLengthStaysWhereItIs() {
        val state = state()
        state.observe(PlayerFact.Progress(310_000, 300_000))
        state.step(1)
        assertEquals(310_000, state.scrub)
    }

    @Test fun unknownLengthStepsAheadAndBackTenSecondsEachWayAndStopsAtZero() {
        val state = TvPlayerState(PlaybackInput("lease", "https://media.example/movie.mp4",
            positionMillis = 5_000), emptyList(), TvPlayerScene.Controls)
        assertNull(state.duration)
        state.step(1)
        assertEquals(15_000, state.scrub)
        state.step(-1); state.step(-1)
        assertEquals(0, state.scrub)
        state.step(-1)
        assertEquals(0, state.scrub)
    }

    @Test fun unknownLengthHeldStepsKeepAccumulatingWithoutAnEndStop() {
        val state = TvPlayerState(PlaybackInput("lease", "https://media.example/movie.mp4",
            positionMillis = 60_000), emptyList(), TvPlayerScene.Controls)
        assertNull(state.duration)
        repeat(7) { state.step(1) }
        assertEquals(130_000, state.scrub)
        var command: PlayerCommand? = null
        state.commit { command = it }
        assertEquals(PlayerCommand.Seek(130_000), command)
        assertNull(state.scrub)
    }

    @Test fun unknownLengthStepKeepsAnExplicitPreviewUntilBackCancelsIt() {
        val state = state()
        state.duration = null
        state.step(1)
        assertEquals(70_000, state.scrub)
        var closed = 0
        assertTrue(state.back(close = { closed++ }))
        assertNull(state.scrub)
        assertEquals(0, closed)
    }

    @Test fun unknownLengthStepStaysInsideAGatewayListedLength() {
        val input = PlaybackInput("lease", "https://media.example/index.m3u8", positionMillis = 295_000, durationMillis = 300_000,
            remoteSeek = { _: Long -> })
        val state = TvPlayerState(input, emptyList(), TvPlayerScene.Controls)
        input.length.buffered(360_000)
        state.observe(input.observed(PlayerFact.Progress(295_500, 300_000)))
        assertNull(state.duration)
        state.step(1)
        assertEquals(300_000, state.scrub)
        state.observe(input.observed(PlayerFact.Progress(310_000, 300_000)))
        state.scrub = null
        state.step(1)
        assertEquals(310_000, state.scrub)
    }

    @Test fun mediaKeysClampToTheMediaLength() {
        val state = TvPlayerState(PlaybackInput("lease", "https://media.example/movie.mp4",
            positionMillis = 295_000, durationMillis = 300_000), emptyList(), TvPlayerScene.Controls)
        var command: PlayerCommand? = null
        state.skip(MediaSkipMillis) { command = it }
        assertEquals(PlayerCommand.Seek(300_000), command)
        assertEquals(300_000, state.position)
    }
}
