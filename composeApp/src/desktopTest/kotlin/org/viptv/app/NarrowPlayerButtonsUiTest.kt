package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.viptv.app.cast.*
import org.viptv.app.connection.ServerIdentity
import org.viptv.app.features.live.LiveSurf
import org.viptv.app.features.live.surfRing
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.PlayerFact
import org.viptv.app.theme.Palette
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.*
import kotlin.test.*

@OptIn(ExperimentalComposeUiApi::class)
class NarrowPlayerButtonsUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val phones = listOf(320, 360, 375, 390, 412, 430)
    private val narrow = phones + listOf(600, 768, 999)

    @Test fun aNarrowWindowHasTheCastButtonBesideTheTransport() {
        for (width in narrow) Player(width).use { player ->
            val cast = assertNotNull(player.control("Cast"), "$width: no Cast button; saw ${player.names()}")
            assertEquals(1, player.names().count { it == "Cast" }, "$width")
            assertEquals(player.bounds("Play").center.y, cast.boundsInRoot.center.y, 1f, "$width: Cast stands in the first row")
            assertTrue(cast.boundsInRoot.right <= player.bounds("Enter picture in picture").left + 1f, "$width: Cast stands before picture in picture")
            cast.config[SemanticsActions.OnClick].action!!.invoke()
            assertEquals(1, player.sender.chosen, "$width: pressing Cast opens the device choice")
        }
    }

    @Test fun aLiveChannelHasTheCastButtonToo() {
        for (width in narrow) Player(width, live = true).use { player ->
            assertNotNull(player.control("Next channel"), "$width: not a live player; saw ${player.names()}")
            assertNotNull(player.control("Cast"), "$width: no Cast button; saw ${player.names()}")
            player.assertEveryButtonHasRoom()
        }
    }

    @Test fun withoutACastDeviceTheRowHasNoCastButton() = Player(390, link = CastLink.None).use { player ->
        assertNull(player.control("Cast"))
        player.assertEveryButtonHasRoom()
    }

    @Test fun everyButtonKeepsItsRoomWithEverythingOn() {
        for (width in narrow) for (label in listOf(null, "Example source · 1080p")) Player(width, label).use { it.assertEveryButtonHasRoom() }
    }

    @Test fun streamsIsNeverCutOff() {
        for (width in narrow) Player(width).use { player ->
            assertNotNull(player.control("Streams"), "$width: no Streams button; saw ${player.names()}")
            assertFalse(player.cutOff("Streams"), "$width: Streams is cut off")
            if (width >= 375) assertTrue(player.written("Streams"), "$width: there is room for the word")
        }
    }

    private inner class Player(private val width: Int, label: String? = null, link: CastLink = CastLink.Available, live: Boolean = false) : AutoCloseable {
        private val clock = ControllerClock()
        val sender = Sender(link)
        private val cast = CastController(clock.scope, Host).apply { attach(sender) }
        private val surf = if (live) LiveSurf(clock.scope) { }.also { it.start(surfRing, surfRing.first().id) } else null
        private val scene: ImageComposeScene = uiScene(width, HEIGHT) { ViptvTheme {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                CompositionLocalProvider(LocalCast provides CastUi(CastState(link), cast)) {
                    PlayerScreen(null, true, {}, {}, {}, title = if (live) null else episode(1), phone = false, canvasColor = Palette.background,
                        preview = if (live) null else PlayerFact.Progress(842_000, 3_132_000), chooseSources = {},
                        liveSurf = surf, liveChannel = surf?.playing,
                        tvExtras = if (live) TvPlaybackExtras(sourceLabel = label)
                            else TvPlaybackExtras(sourceLabel = label, episodes = listOf(episode(1), episode(2)), nextEpisode = episode(2)),
                        playEpisode = {}, toggleFullscreen = {}, togglePictureInPicture = {}, controlInsets = WindowInsets(0, 0, 0, 0))
                }
            }
        } }

        init {
            clock.settle()
            repeat(20) { scene.renderFrame(it * 16_666_667L) }
        }

        private val buttons get() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
            .filter { it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.top > HEIGHT / 2 }
        fun names() = buttons.map(::name)
        fun control(name: String) = buttons.firstOrNull { name(it) == name }
        fun bounds(name: String) = assertNotNull(control(name), "$width: no \"$name\"; saw ${names()}").boundsInRoot
        private fun texts(text: String) = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
            .filter { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true }
        fun written(text: String) = texts(text).isNotEmpty()
        fun cutOff(text: String) = texts(text).any { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            results.single().let { it.didOverflowHeight || it.isLineEllipsized(it.lineCount - 1) }
        }

        fun assertEveryButtonHasRoom() {
            val placed = buttons
            placed.forEach { button ->
                val at = button.boundsInRoot
                assertTrue(at.width >= 40f && at.height >= 40f, "$width: ${name(button)} is ${at.width}×${at.height}")
                assertTrue(at.left >= 0f && at.right <= width, "$width: ${name(button)} at $at leaves the window")
                placed.filter { it.id != button.id }.forEach {
                    assertFalse(at.overlaps(it.boundsInRoot), "$width: ${name(button)} at $at lies on ${name(it)} at ${it.boundsInRoot}")
                }
            }
        }

        override fun close() { scene.close(); clock.close() }
    }

    private fun name(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
        ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun episode(number: Long) = Card(MediaIdentity("episode-$number", "series", emptyList(), EpisodeCoordinates("aired", 1, number)),
        metadata = CardMetadata(runtime_minutes = 52), provider_id = "fixture", title = "Episode $number", badges = emptyList(),
        parent_identity = MediaIdentity("show", "series", emptyList()))

    private class Sender(start: CastLink) : CastSender by NoCastSender {
        override val link = MutableStateFlow(start)
        var chosen = 0
        override fun choose() { chosen++ }
    }

    private object Host : CastHost {
        override val profileId = "viewer"
        override val server: ServerIdentity? = null
        override val senderName = "Browser"
        override suspend fun admit(target: CastTarget, source: SourceCandidate, client: JsonObject, positionMillis: Long?, defaultReceiver: Boolean): CastLease? = null
        override suspend fun channelSource(target: CastTarget): SourceCandidate? = null
        override fun chooseSource(target: CastTarget) = Unit
        override fun playHere(target: CastTarget, positionMillis: Long?) = Unit
        override fun started(target: CastTarget) = Unit
        override fun refusal(error: Exception): String? = null
    }

    private companion object { const val HEIGHT = 844 }
}
