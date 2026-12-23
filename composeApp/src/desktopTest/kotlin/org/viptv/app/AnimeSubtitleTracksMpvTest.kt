package org.viptv.app

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.viptv.app.connection.ProfilePreferences
import org.viptv.app.guardrails.RealPlayerTest
import org.viptv.app.player.*
import org.viptv.app.player.mpv.MpvSession
import java.io.File
import kotlin.test.*

@RealPlayerTest
class AnimeSubtitleTracksMpvTest {
    @Test fun mpvReportsBothAnimeTracksByNameAndPicksTheFullOne() = runBlocking {
        val file = File.createTempFile("viptv-anime-", ".mkv").apply {
            deleteOnExit()
            writeBytes(requireNotNull(AnimeSubtitleTracksMpvTest::class.java.getResourceAsStream("/subtitles/anime-signs-full.mkv")).readBytes())
        }
        val session = MpvSession(PlaybackInput("anime", file.path, preferences = ProfilePreferences(preferred_subtitle_language = "en")))
        try {
            session.property("vo", "null")
            session.property("ao", "null")
            session.command("loadfile", file.path, "replace")
            val state = withTimeout(20_000) { session.state.first { it.loaded && it.subtitles.size == 2 } }
            assertEquals(listOf("Signs & Songs · English", "Full Subtitles · English"), state.subtitles.map { it.label })
            assertEquals(listOf(true, false), state.subtitles.map { it.forced })
            assertEquals(listOf("Japanese" to "Mono", "English" to "Mono"), state.audio.map { it.name to it.detail })
            assertEquals(listOf(true, false), state.subtitles.map { it.default })
            assertEquals(state.subtitles.single { it.name == "Full Subtitles" }.id, fullDialogueSubtitle(state.subtitles, "en"))
            assertEquals(state.subtitles.single { it.name == "Signs & Songs" }.id,
                dubSignsSubtitle(state.subtitles, "foreign", "en", "en", state.audio.single { it.name == "English" }.language))
            assertNull(dubSignsSubtitle(state.subtitles, "foreign", "en", "en", state.audio.single { it.name == "Japanese" }.language))
        } finally { session.closeAfterRenderer(); withTimeout(WAIT_TIMEOUT) { session.closed.await() }; file.delete() }
    }
}
