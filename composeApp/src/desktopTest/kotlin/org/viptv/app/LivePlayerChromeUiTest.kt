@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Rule
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.SurfSettleMillis
import org.viptv.app.features.live.surfRing
import org.viptv.app.features.player.PlayerChromePolicy
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.features.player.TvPlayerScene
import org.viptv.app.features.player.TvPlayerScreen
import org.viptv.app.features.player.TvPlayerState
import org.viptv.app.features.player.playerChromePolicy
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import kotlin.test.*

class LivePlayerChromeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val channel = surfRing.first()
    private val episode = Card(MediaIdentity("private-24", "series", emptyList(), EpisodeCoordinates("aired", 1, 24)),
        provider_id = "test", title = "Episode 24", subtitle = "S1 E24", badges = emptyList())

    private fun flatten(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::flatten)
    private fun nodes(scene: ImageComposeScene) = scene.semanticsOwners.flatMap { flatten(it.rootSemanticsNode) }
    private fun texts(scene: ImageComposeScene) = nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
    private fun descriptions(scene: ImageComposeScene) = nodes(scene).flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private inner class TvLive : AutoCloseable {
        val timers = TestScope()
        val tuned = mutableListOf<Long>()
        val surf = LiveSurf(timers) { tuned += it.number }.also { it.start(surfRing, channel.id) }
        var paused by mutableStateOf(false)
        var toggles = 0
        private var time = 0L
        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) {
                Box(Modifier.fillMaxSize()) {
                    TvPlayerScreen(
                        PlaybackInput("live", "https://media.example/live.m3u8", live = true),
                        paused,
                        toggle = { toggles++; paused = !paused },
                        observe = {},
                        close = {},
                        title = channel.channel.card,
                        extras = TvPlaybackExtras(nextEpisode = episode, episodes = listOf(episode)),
                        chooseSources = null,
                        playEpisode = { },
                        retry = null,
                        backChanged = { },
                        playbackKey = "live",
                        initialFacts = listOf(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted), PlayerFact.Status("Playing")),
                        liveSurf = surf,
                        surface = { _, _, _, modifier, _, _ -> Box(modifier) },
                    )
                }
            }
        }

        fun frames(count: Int = 30) = repeat(count) { time += 16_666_667L; scene.render(time).close() }
        fun press(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        fun settle() { timers.advanceTimeBy(SurfSettleMillis); timers.runCurrent() }
        override fun close() { surf.stop(); scene.close() }
    }

    @Test fun tvLivePlayerDrawsNoDeadTimelineAndNeverPausesOnOk() {
        TvLive().use { player ->
            player.frames()
            val text = texts(player.scene)
            val desc = descriptions(player.scene)
            assertTrue("LIVE" in text, "LIVE badge in the TV header: $text")
            assertTrue(channel.channel.card.title in text, "channel title visible: $text")
            assertTrue("Live TV" in text, "Live TV label visible: $text")
            assertTrue("Audio & subtitles" in desc || "Audio & subtitles" in text, "audio and subtitles action: $desc")
            assertTrue(nodes(player.scene).none { it.config.contains(SemanticsActions.SetProgress) }, "live draws no seek slider")
            assertFalse("--:--" in text, "live draws no duration placeholder: $text")
            assertFalse("Next episode" in text || "Next episode" in desc, "live draws no next episode control")
            assertFalse("Episodes" in text || "Episodes" in desc, "live draws no episode control")

            player.press(Key.DirectionCenter); player.frames(4)
            assertEquals(0, player.toggles, "OK does not toggle live playback")
            assertFalse(player.paused)
            player.press(Key.Enter); player.frames(4)
            assertEquals(0, player.toggles, "Enter does not toggle live playback")
            assertFalse(player.paused)
            player.press(Key.Escape); player.frames(4)
            player.press(Key.DirectionCenter); player.frames(4)
            assertEquals(0, player.toggles, "OK in the live OSD does not toggle playback")
            assertFalse(player.paused)
        }
    }

    @Test fun tvLiveChannelUpAndDownSwitchChannels() {
        TvLive().use { player ->
            player.frames()
            assertEquals("ch-3625", player.surf.view.shown?.id)
            player.press(Key.ChannelUp)
            player.frames(2)
            assertEquals("ch-3626", player.surf.view.shown?.id)
            player.settle()
            assertEquals(listOf(3626L), player.tuned)
            player.press(Key.ChannelDown)
            player.frames(2)
            assertEquals("ch-3625", player.surf.view.shown?.id)
            player.settle()
            assertEquals(listOf(3626L, 3625L), player.tuned)
        }
    }

    @Test fun vodDesktopPlayerKeepsSeekScrubberSpeedAndPause() {
        val scene = ImageComposeScene(1280, 720, Density(1f)) {
            ViptvTheme(television = false, pointer = true) {
                PlayerScreen(null, false, {}, {}, {}, title = episode, preview = PlayerFact.Progress(842_000, 3_132_000),
                    phone = false, tvExtras = TvPlaybackExtras(episodes = listOf(episode)), playEpisode = { })
            }
        }
        try {
            repeat(20) { scene.render(it * 16_666_667L).close() }
            val text = texts(scene)
            val desc = descriptions(scene)
            assertTrue("Back 10 seconds" in desc, "VOD keeps -10: $desc")
            assertTrue("Forward 10 seconds" in desc, "VOD keeps +10: $desc")
            assertTrue("1×" in text, "VOD keeps speed: $text")
            assertTrue("Pause" in desc, "VOD keeps pause: $desc")
            assertTrue(nodes(scene).any { it.config.contains(SemanticsActions.SetProgress) }, "VOD keeps the scrubber")
        } finally {
            scene.close()
        }
    }
}

class LivePlayerChromePolicyTest {
    private val video = Card(MediaIdentity("movie", "movie", emptyList()), provider_id = "test", title = "Movie", badges = emptyList())
    private val channel = Card(MediaIdentity("channel", "channel", emptyList()), provider_id = "test", title = "Channel", badges = emptyList())
    private val liveKind = Card(MediaIdentity("live", "live", emptyList()), provider_id = "test", title = "Channel", badges = emptyList())

    @Test fun livePolicyOwnsVodExclusionsAndLeavesVodIntact() {
        val flagged = playerChromePolicy(PlaybackInput("live", "https://media.example/live", live = true), video, 300_000)
        assertTrue(flagged.live)
        assertFalse(flagged.showsSeek)
        assertFalse(flagged.showsTimeline)
        assertFalse(flagged.showsSpeed)
        assertFalse(flagged.showsNext)
        assertFalse(flagged.showsEpisodes)

        for (title in listOf(channel, liveKind)) {
            val inferred = playerChromePolicy(null, title, null)
            assertEquals(PlayerChromePolicy(live = true), inferred)
        }

        val vod = playerChromePolicy(PlaybackInput("vod", "https://media.example/movie"), video, 300_000)
        assertFalse(vod.live)
        assertTrue(vod.showsSeek && vod.showsTimeline && vod.showsSpeed && vod.showsNext && vod.showsEpisodes)
    }

    @Test fun liveStateIgnoresDirectionScrub() {
        val state = TvPlayerState(PlaybackInput("live", "https://media.example/live", live = true, durationMillis = 300_000),
            emptyList(), TvPlayerScene.Controls)
        assertTrue(state.live)
        state.step(1)
        assertNull(state.scrub)
        state.skip(10_000)
        assertNull(state.scrub)
        assertEquals(0, state.position)
    }
}
