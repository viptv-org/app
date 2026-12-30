@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package org.viptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.PendingMutationUi
import org.viptv.app.connection.RemoteFailure
import org.viptv.app.connection.LocalConnection
import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.features.player.PlayerRoute
import org.viptv.app.features.player.PlayerScreen
import org.viptv.app.features.player.tvLiveFavourite
import org.viptv.app.features.player.TvPlaybackExtras
import org.viptv.app.player.PlaybackInput
import org.viptv.app.player.PlaybackSurface
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.chooseLiveChannel
import org.viptv.app.state.filterLive
import org.viptv.app.state.filterLiveFavorites
import org.viptv.app.state.isLiveFavorite
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.state.observePlaybackFor
import org.viptv.app.state.playSource
import org.viptv.app.state.togglePlayingFavorite
import org.viptv.app.state.withSourceList
import org.viptv.app.state.playLive
import org.viptv.app.theme.ViptvTheme
import org.viptv.engine.wire.Availability
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.LiveChannel
import org.viptv.engine.wire.LivePage
import org.viptv.engine.wire.LiveQuery
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

class TvLivePlayerFavouriteUiTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val deterministicImages = DeterministicImageLoaderRule()

    private val audio = "Audio & subtitles"
    private val favourite = "Favourite channel"
    private val remove = "Remove favourite channel"

    private fun channel(id: String) = LiveChannel(id, "fixture", Card(
        MediaIdentity(id, "live", emptyList()), provider_id = "fixture", title = "Channel $id", badges = emptyList()))

    private inner class Player(val width: Int = 1920, val sourceVisible: Boolean = true) : AutoCloseable {
        val fixture = LocalSetupFixture()
        val clock = fixture.clock
        private val page = LivePage(listOf(channel("A"), channel("B")), emptyList(), emptyList(), complete = true, availability = Availability.AVAILABLE)
        val favouriteReads = EngineRequests<Set<String>>()
        val writes = EngineRequests<Pair<String, Boolean>>()
        var reply = CompletableDeferred<Unit>()
        var saved = emptySet<String>()
        val sourceReads = EngineRequests<String>()
        val alternate = SourceCandidate("alternate-A", "fixture", "Alternate A")
        var sourcesB = CompletableDeferred(listOf(SourceCandidate("source-B", "fixture", "Feed B")))
        private val target = liveFavoriteTarget("A")
        val device = object : LocalConnection by fixture.local {
            override suspend fun liveChannels(profile: String, query: LiveQuery) = page
            override suspend fun liveFavorites(profile: String): Set<String> = saved.also { favouriteReads += it }
            override suspend fun liveSources(profile: String, channel: String): List<SourceCandidate> {
                sourceReads += channel
                return if (channel == "B") sourcesB.await() else listOf(SourceCandidate("source-$channel", "fixture", "Feed $channel"), alternate)
            }
            override suspend fun openSource(id: String) = PlaybackInput(id, "https://playback.invalid/$id", profileId = "viewer", live = id != "vod")
            override suspend fun setLiveFavorite(profile: String, channel: String, saved: Boolean): Set<String> {
                assertEquals("viewer", profile)
                writes += channel to saved
                reply.await()
                this@Player.saved = if (saved) this@Player.saved + channel else this@Player.saved - channel
                return this@Player.saved
            }
        }
        val controller = fixture.controller().apply {
            local = device
            mutable.value = ApplicationState(screen = Screen.Live, selectedProfile = "viewer", localMode = true,
                livePage = page,
                liveFavoritesAvailable = true, preferences = PreferencesSnapshot())
        }
        var renderer: ((PlayerFact) -> Unit)? = null
        lateinit var focus: FocusManager
        var frame = 0L
        val scene = uiScene(width, width * 9 / 16) {
            ViptvTheme(television = true) {
                val state by controller.state.collectAsState()
                focus = LocalFocusManager.current
                val surface: PlaybackSurface = { _, _, _, modifier, fact, _ ->
                    SideEffect { renderer = fact }
                    Box(modifier.background(Color(0xFF334B61)))
                }
                if (state.screen == Screen.Player) CompositionLocalProvider(LocalPendingMutation provides PendingMutationUi(state.mutations)) {
                    if (sourceVisible) PlayerRoute(state, controller, television = true, phone = false,
                        browser = false, backChanged = {}, surface = surface)
                    else {
                        val input = state.playback
                        val star = state.tvLiveFavourite(input, controller::togglePlayingFavorite)
                        PlayerScreen(input, state.paused, {}, { controller.observePlaybackFor(input, it) }, {}, state.sourceTitle,
                            television = true, tvExtras = TvPlaybackExtras(liveFavourite = star), surface = surface)
                    }
                }
            }
        }

        fun open() {
            clock.act { controller.playLive("A") }
            until("the fake Live renderer") { renderer != null }
        }

        fun show() {
            open()
            present()
            focusOn(audio)
        }

        fun showVod() {
            clock.act {
                val title = Card(MediaIdentity("vod", "movie", emptyList()), provider_id = "fixture", title = "Synthetic film", badges = emptyList())
                val source = SourceCandidate("vod", "fixture", "Film")
                controller.mutable.value = controller.state.value.copy(sourceTitle = title).withSourceList(title, rows = listOf(source))
                controller.playSource(source)
            }
            until("the film renderer") { renderer != null }
            present()
            until("the film controls") { node(audio) != null }
        }

        fun focusOn(name: String) = until("$name to take focus") { focused()?.let(::label) == name }

        fun focusStar(name: String = favourite) {
            if (sourceVisible) { press(Key.DirectionRight); focusOn("Source") }
            press(Key.DirectionRight)
            focusOn(name)
        }

        fun guide() {
            press(Key.Guide)
            until("the playing channel in the guide") { focused()?.let(::label)?.contains("Channel A") == true }
        }

        fun resume() {
            press(Key.Enter)
            until("the fullscreen controls are closed") { focused()?.let(::label) == "" && node(audio) == null }
            press(Key.Spacebar)
            focusOn(audio)
        }

        fun settleWrite(error: Exception? = null) {
            clock.act { if (error == null) reply.complete(Unit) else reply.completeExceptionally(error) }
            until("the channel write to settle") { !controller.state.value.mutations.isPending(target) }
            reply = CompletableDeferred()
        }

        fun fact(fact: PlayerFact) = clock.act { assertNotNull(renderer)(fact) }
        fun present() = fact(PlayerFact.Presentation(PresentationProof.NativeRendererPresented))
        fun until(what: String, condition: () -> Boolean) {
            frame = scene.renderUntil(clock, from = frame, what = { what }, condition = condition)
        }

        fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
        fun node(name: String) = nodes().firstOrNull { label(it) == name }
        fun focused() = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        fun down(key: Key) = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
        fun up(key: Key) = scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        fun press(key: Key) {
            if (!down(key)) when (key) {
                Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
                Key.DirectionLeft -> focus.moveFocus(FocusDirection.Left)
                Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
                Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            }
            up(key)
        }

        override fun close() {
            scene.close()
            fixture.close(controller)
        }
    }

    @Test fun theFullscreenLiveRowTogglesThePlayingChannelWithoutMovingFocus() = Player().use { player ->
        player.show()
        player.press(Key.DirectionRight)
        player.until("Source to take focus") { player.focused()?.let(::label) == "Source" }
        val source = assertNotNull(player.focused()).boundsInRoot
        player.press(Key.DirectionRight)
        player.until("the star directly after Source to take focus") { player.focused()?.let(::label) == favourite }
        val button = assertNotNull(player.focused())
        val star = button.boundsInRoot
        assertEquals(Role.Switch, button.config.getOrNull(SemanticsProperties.Role))
        assertEquals(ToggleableState.Off, button.config.getOrNull(SemanticsProperties.ToggleableState))
        assertEquals(56f, star.width, 1f)
        assertEquals(56f, star.height, 1f)
        assertEquals(1080f - 178f, star.bottom, 1f)
        assertEquals(source.center.y, star.center.y, 1f)
        assertEquals(12f, star.left - source.right, 1f)

        player.press(Key.DirectionRight)
        player.focusOn(favourite)

        val playing = player.controller.state.value.playback
        player.down(Key.Enter)
        player.down(Key.Enter)
        player.clock.settle()
        assertTrue(player.writes.isEmpty(), "OK activates on release, not down or repeat")
        player.up(Key.Enter)
        player.until("the focused star to fill before the write settles") { player.focused()?.let(::label) == remove && player.writes.isNotEmpty() }
        assertEquals(listOf("A" to true), player.writes.toList())
        assertSame(playing, player.controller.state.value.playback)
        assertEquals(star, player.focused()?.boundsInRoot)
        assertEquals(ToggleableState.On, player.focused()?.config?.getOrNull(SemanticsProperties.ToggleableState))
        assertContains(assertNotNull(player.focused()?.config?.getOrNull(SemanticsProperties.StateDescription)), "Saving…")
        player.press(Key.Enter)
        player.clock.settle()
        assertEquals(listOf("A" to true), player.writes.toList(), "another press during a write is ignored")
        player.settleWrite()
        player.press(Key.DirectionLeft)
        player.focusOn("Source")
        player.press(Key.DirectionRight)
        player.focusOn(remove)
        player.press(Key.Enter)
        player.focusOn(favourite)
        assertEquals(listOf("A" to true, "A" to false), player.writes.toList())
        player.settleWrite()
        assertSame(playing, player.controller.state.value.playback)
    }

    @Test fun withoutSourceTheStarFollowsAudioAndReturnsThereWhenItDisappears() = Player(1280, sourceVisible = false).use { player ->
        player.show()
        val opener = assertNotNull(player.focused()).boundsInRoot
        player.focusStar()
        val star = assertNotNull(player.focused()).boundsInRoot
        assertEquals(56f * 1280f / 1920f, star.width, 1f)
        assertEquals(8f, star.left - opener.right, 1f)
        assertEquals(opener.center.y, star.center.y, 1f)
        player.press(Key.DirectionLeft)
        player.focusOn(audio)
        player.focusStar()
        player.press(Key.DirectionDown)
        player.focusOn(audio)
        player.focusStar()
        player.down(Key.Enter)
        player.press(Key.DirectionLeft)
        player.focusOn(audio)
        player.focusStar()
        player.up(Key.Enter)
        player.clock.settle()
        assertTrue(player.writes.isEmpty(), "losing focus cancels the held OK")
        player.clock.act { player.controller.mutable.value = player.controller.state.value.copy(liveFavoritesAvailable = false) }
        player.focusOn(audio)
        assertNull(player.node(favourite))
    }

    @Test fun aFailedSaveRestoresTheSameFocusedToggleAndAnnouncesTheFailure() = Player().use { player ->
        player.show()
        player.focusStar()
        player.press(Key.Enter)
        player.focusOn(remove)
        player.settleWrite(RemoteFailure(403, "Request refused"))
        player.focusOn(favourite)
        val notice = assertNotNull(player.controller.state.value.playerNotice)
        player.until("the nonmodal player notice") { player.node(notice.text) != null }
        player.fact(PlayerFact.Status("Buffering"))
        player.until("the rebuffering spinner") { player.nodes().any { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null } }
        assertEquals(favourite, player.focused()?.let(::label), "rebuffering keeps focus on the rolled-back star")
        player.fact(PlayerFact.Status("Playing"))
        player.until("the notice to expire") { player.node(notice.text) == null }
        assertEquals(listOf("A" to true), player.writes.toList(), "no automatic retry")
        player.press(Key.Enter)
        player.focusOn(remove)
        player.settleWrite()
        player.press(Key.Enter)
        player.focusOn(favourite)
        player.settleWrite(RemoteFailure(504, "Request timed out"))
        player.focusOn(remove)
        assertEquals(listOf("A" to true, "A" to true, "A" to false), player.writes.toList())
    }

    @Test fun fullscreenAndGuideShareTheOptimisticValueAndPendingWrite() = Player().use { player ->
        player.show()
        val playing = player.controller.state.value.playback
        player.focusStar()
        player.press(Key.Enter)
        player.focusOn(remove)
        player.guide()
        val readsBeforeFilter = player.favouriteReads.size
        player.clock.act { player.controller.filterLiveFavorites() }
        player.until("the guide to reload favourites while the write is pending") { player.favouriteReads.size > readsBeforeFilter }
        assertEquals(emptySet(), player.favouriteReads.last())
        assertTrue(player.controller.state.value.isLiveFavorite("A"), "the old saved set cannot overwrite a pending add")
        player.clock.act { player.controller.filterLive(group = null) }
        player.until("the guide to leave the favourites filter") { !player.controller.state.value.liveFavoritesOnly && player.focused()?.let(::label)?.contains("Channel A") == true }
        player.press(Key.Bookmark)
        player.clock.settle()
        assertEquals(listOf("A" to true), player.writes.toList())
        player.settleWrite()
        player.press(Key.Bookmark)
        player.until("the guide to remove the saved channel") { player.writes.toList() == listOf("A" to true, "A" to false) }
        player.resume()
        player.focusStar()
        assertContains(assertNotNull(player.focused()?.config?.getOrNull(SemanticsProperties.StateDescription)), "Saving…")
        player.settleWrite(RemoteFailure(504, "Request timed out"))
        player.focusOn(remove)
        assertSame(playing, player.controller.state.value.playback)
    }

    @Test fun aPendingOrFailedTuneCanOnlyToggleTheStillPresentedChannel() = Player().use { player ->
        player.show()
        val playing = player.controller.state.value.playback
        player.focusStar()
        player.sourcesB = CompletableDeferred()
        assertTrue(player.clock.act { player.controller.chooseLiveChannel("B") })
        player.until("the candidate's lookup to start") { "B" in player.sourceReads }
        player.press(Key.Enter)
        player.focusOn(remove)
        player.settleWrite()
        player.clock.act { player.sourcesB.complete(emptyList()) }
        player.until("the candidate to be marked unavailable") { player.controller.liveSurf.view.unplayable == "B" }
        player.press(Key.Enter)
        player.focusOn(favourite)
        assertSame(playing, player.controller.state.value.playback)
        assertEquals(listOf("A" to true, "A" to false), player.writes.toList())
    }

    @Test fun releasingOkAfterAnotherChannelPresentsDoesNotSaveTheReplacement() = Player().use { player ->
        player.show()
        player.focusStar()
        val oldRenderer = assertNotNull(player.renderer)
        player.down(Key.Enter)
        assertTrue(player.clock.act { player.controller.chooseLiveChannel("B") })
        player.until("B to have its own renderer") { player.controller.state.value.playback?.id == "source-B" && player.renderer !== oldRenderer }
        player.clock.act { oldRenderer(PlayerFact.Presentation(PresentationProof.NativeRendererPresented)) }
        assertNull(player.controller.state.value.presentation, "A's old renderer cannot confirm B")
        assertNull(player.node(favourite), "B has not presented")
        player.present()
        player.focusOn(audio)
        player.focusStar()
        player.up(Key.Enter)
        player.clock.settle()
        assertTrue(player.writes.isEmpty())
        player.press(Key.Enter)
        player.focusOn(remove)
        assertEquals(listOf("B" to true), player.writes.toList())
    }

    @Test fun theSavedValueFollowsASourceChangeButALateFailureDoesNotFollowATune() = Player().use { player ->
        player.show()
        player.focusStar()
        player.press(Key.Enter)
        player.focusOn(remove)
        player.settleWrite()
        player.clock.act { player.controller.playSource(player.alternate) }
        player.until("the alternate A stream") { player.controller.state.value.playback?.id == "alternate-A" }
        player.present()
        player.focusOn(audio)
        player.focusStar(remove)
        player.press(Key.Enter)
        player.focusOn(favourite)
        assertTrue(player.clock.act { player.controller.chooseLiveChannel("B") })
        player.until("the B stream") { player.controller.state.value.playback?.id == "source-B" }
        player.present()
        player.focusOn(audio)
        player.focusStar()
        player.settleWrite(RemoteFailure(504, "Request timed out"))
        player.focusOn(favourite)
        assertTrue(player.controller.state.value.isLiveFavorite("A"))
        assertNull(player.controller.state.value.playerNotice, "A's failure does not interrupt B")
    }

    @Test fun unopenedLiveAndOnDemandHaveNoFavouriteControl() {
        Player().use { player ->
            player.open()
            assertNull(player.node(favourite))
            assertNull(player.node(remove))
        }
        Player().use { player ->
            player.showVod()
            assertNull(player.node(favourite))
            assertNull(player.node(remove))
        }
    }

    private fun label(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
        ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
}
