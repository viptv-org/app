@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.runtime.*
import androidx.compose.ui.semantics.*
import coil3.PlatformContext
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.features.player.PlayerChromeTag
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.settings.DeviceRecord
import org.viptv.app.features.settings.deviceRecordStore
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlayerCommand
import org.viptv.app.player.PlayerFact
import org.viptv.app.preview.PreviewData
import org.viptv.app.state.StartupProgress
import org.viptv.app.state.StartupSignals
import org.viptv.app.state.startupProgress
import org.viptv.app.theme.ViptvTheme
import kotlin.test.*

@RunWith(CaseRunner::class)
class VolumeAfterPlaybackChangeUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    class Layout(val name: String, val width: Int, val height: Int) {
        override fun toString() = name
    }

    private val layouts = listOf(Layout("wide", 1280, 720), Layout("narrow", 390, 844))
    private val record = deviceRecordStore(PlatformContext.INSTANCE, DeviceRecord.Playback)
    private val saved = record.read()

    @BeforeTest fun startAtFullVolume() = record.write("{}")
    @AfterTest fun restoreTheVolume() = record.write(saved ?: "{}")

    @Test @Each("layouts") fun muteSilencesTheFilmThatStartedBeforeTheControlsHadFaded(layout: Layout) = Page(layout).use { page ->
        page.startAnotherFilmBeforeTheControlsHaveFaded()
        page.mute()
        assertEquals(listOf<PlayerCommand>(PlayerCommand.Volume(0f)), page.commands.toList(), "$layout: the new film keeps its sound")
    }

    private class Page(private val layout: Layout) : AutoCloseable {
        val commands = RecordedList<PlayerCommand>()
        private var film by mutableStateOf(film("film"))
        private var opening by mutableStateOf<StartupProgress?>(null)
        private val facts = flowOf(PlayerFact.Progress(60_000, 3_132_000), PlayerFact.Status("Playing"))
        private var millis = 0L
        private val scene = uiScene(layout.width, layout.height) {
            ViptvTheme(pointer = true) {
                PlayerScreen(film, false, {}, {}, {}, PreviewData.playerTitle, startup = opening, externalFacts = facts,
                    surface = { _, _, _, _, _, sent -> LaunchedEffect(sent) { sent.collect { commands += it } } })
            }
        }

        init { advance(480) }

        fun startAnotherFilmBeforeTheControlsHaveFaded() {
            opening = startupProgress(null, StartupSignals(opening = true))
            advance(96)
            assertTrue(nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerChromeTag }, "$layout: the controls still fade out")
            film = film("another film")
            opening = null
            advance(320)
        }

        fun mute() {
            val button = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Mute or unmute") == true &&
                it.config.contains(SemanticsActions.OnClick) }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            advance(32)
        }

        private fun advance(by: Long) = repeat((by / 16).toInt()) { millis += 16; scene.renderFrame(millis * 1_000_000L) }
        private fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        private fun film(id: String) = PlaybackInput(id, "https://example.invalid/film.m3u8", positionMillis = 60_000, durationMillis = 3_132_000)

        override fun close() = scene.close()
    }
}
