@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import kotlin.test.*
import org.junit.Rule
import org.viptv.app.features.live.*
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.LiveProgram as WireProgram

class LiveProgrammeNewFlagTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val clock = LiveClock(originMillis = 0, nowMillis = 20 * 60_000L)
    private fun minutes(n: Int) = n * 60_000L

    private fun channel(number: String, title: String, vararg programs: WireProgram) = LiveChannel(
        Card(MediaIdentity("live-$number", "channel", emptyList()), provider_id = "m3u:1", title = title, badges = emptyList()),
        id = number, connectionId = "m3u:1", number = number, programs = programs.map { it.toLiveProgram(clock) })

    private val channels = listOf(
        channel("4", "WNBC", WireProgram("a", "Jeopardy!", "Three new contestants.", minutes(0), minutes(60), new = true),
            WireProgram("b", "Evening News", null, minutes(60), minutes(120))),
        channel("7", "WABC", WireProgram("c", "Wheel of Fortune", null, minutes(0), minutes(60)),
            WireProgram("d", "Late Show  ᴺᵉʷ", null, minutes(60), minutes(120))))

    @Test fun aProgrammeFlaggedNewShowsTheBadgeWithoutATitleMarker() {
        val programs = channels.flatMap { it.programs }.associateBy { it.id }
        assertEquals("NEW", programs.getValue("a").flag, "the wire flag alone makes it new")
        assertEquals("Jeopardy!", programs.getValue("a").title)
        assertNull(programs.getValue("b").flag)
        assertNull(programs.getValue("c").flag)
        assertEquals("Late Show" to "NEW", programs.getValue("d").let { it.title to it.flag }, "the title marker still counts")

        val scene = ImageComposeScene(1920, 1080, Density(1f)) {
            ViptvTheme(television = true) { Surface(Modifier.fillMaxSize(), color = Palette.background) {
                CompositionLocalProvider(LocalLiveClock provides clock) {
                    LiveScreen(channels, television = true, start = 0, now = clock.nowMinute, watch = {})
                }
            } }
        }
        try {
            repeat(30) { scene.render(it * 16_666_667L).close() }
            val texts = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }
                .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
            assertTrue("NEW" in texts, "the guide draws a NEW badge: $texts")
            assertTrue(texts.none { "ᴺᵉʷ" in it }, "no title shows the raw marker")
            System.getenv("VIPTV_LIVE_CAPTURE_DIR")?.let { directory ->
                File(directory).mkdirs()
                scene.render(1_000_000_000L).use { image -> image.encodeToData()!!.use { File(directory, "tv-guide-new-flag.png").writeBytes(it.bytes) } }
            }
        } finally { scene.close() }
    }
}
