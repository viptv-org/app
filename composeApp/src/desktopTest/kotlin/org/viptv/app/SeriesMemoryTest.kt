package org.viptv.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.viptv.app.connection.*
import org.viptv.app.player.PlayerFact
import org.viptv.app.player.PresentationProof
import org.viptv.app.state.*
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.EpisodeCoordinates
import org.viptv.engine.wire.MediaIdentity
import org.viptv.engine.wire.SourceCandidate
import kotlin.test.*

class SeriesMemoryTest {
    private val series = MediaIdentity("show", "series", emptyList())
    private val store = object : RemoteSessionStore {
        override suspend fun read(): SavedRemoteSession? = null
        override suspend fun save(session: SavedRemoteSession) = Unit
        override suspend fun clear() = Unit
    }

    private fun source(group: String?, provider: String = "addon:1") = SourceCandidate("s", provider, "S", binge_group = group)

    private fun show(id: String) = Card(MediaIdentity(id, "series", emptyList(), episode = EpisodeCoordinates("s1e1", 1, 1)),
        provider_id = "stremio", title = id, badges = emptyList(), parent_identity = MediaIdentity(id, "series", emptyList()))

    private fun episode(number: Long) = Card(
        MediaIdentity("show", "series", emptyList(), episode = EpisodeCoordinates("s1e$number", 1, number)),
        provider_id = "stremio", title = "Episode $number", badges = emptyList(), parent_identity = series)

    private fun controller(memory: SourceMemoryStore = SavedMemory()) = ApplicationController(
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined), store, startDeadlineMillis = 60_000)
        .also { it.seriesMemory = SeriesMemoryBook(memory) }

    @Test fun startedEpisodeIsRememberedForLaterEpisodesOfTheSameSeriesAndProfile() {
        val controller = controller()
        controller.rememberStartedSource("default", episode(1), SourceCandidate("s", "addon:1", "S", binge_group = "group-1"))
        assertEquals(SeriesMemory("addon:1", "group-1"), controller.seriesMemoryOf("default", episode(2)))
        assertNull(controller.seriesMemoryOf("other", episode(2)))
        assertNull(controller.seriesMemoryOf("default", episode(2).copy(parent_identity = null,
            identity = MediaIdentity("film", "movie", emptyList()))))
    }

    @Test fun onlyARowWithABingeGroupIsRememberedAndTheLastOneWins() {
        val controller = controller()
        controller.rememberStartedSource("default", episode(1), SourceCandidate("s", "addon:1", "S"))
        assertNull(controller.seriesMemoryOf("default", episode(2)))
        controller.rememberStartedSource("default", episode(1), SourceCandidate("s", "addon:1", "S", binge_group = "group-1"))
        controller.rememberStartedSource("default", episode(2), SourceCandidate("t", "addon:2", "T", binge_group = "group-2"))
        assertEquals(SeriesMemory("addon:2", "group-2"), controller.seriesMemoryOf("default", episode(3)))
    }

    @Test fun anEpisodeWithoutAParentIdentityStillKeysTheSeries() {
        val controller = controller()
        val unparented = episode(4).copy(parent_identity = null)
        controller.rememberStartedSource("default", unparented, SourceCandidate("s", "addon:1", "S", binge_group = "group-1"))
        assertEquals(SeriesMemory("addon:1", "group-1"), controller.seriesMemoryOf("default", episode(5)))
    }

    @Test fun theFirstFrameRemembersTheStartedRow() {
        val controller = controller()
        val source = SourceCandidate("s", "addon:1", "S", binge_group = "group-1")
        controller.mutable.value = ApplicationState(selectedProfile = "default", sourceTitle = episode(1), playingSource = source)
        controller.observePlayback(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
        assertEquals(SeriesMemory("addon:1", "group-1"), controller.seriesMemoryOf("default", episode(2)))
    }

    @Test fun aRestartKeepsEachProfilesSeries() {
        val saved = SavedMemory()
        controller(saved).apply {
            rememberStartedSource("default", episode(1), source("group-1"))
            rememberStartedSource("other", episode(1), source("group-2"))
        }
        val restarted = controller(saved)
        assertEquals(SeriesMemory("addon:1", "group-1"), restarted.seriesMemoryOf("default", episode(2)))
        assertEquals(SeriesMemory("addon:1", "group-2"), restarted.seriesMemoryOf("other", episode(2)))
    }

    @Test fun aManualPickOfAnotherSourceReplacesTheEntry() {
        val saved = SavedMemory()
        val controller = controller(saved)
        controller.rememberStartedSource("default", episode(1), source("group-1"))
        controller.mutable.value = ApplicationState(selectedProfile = "default", sourceTitle = episode(2), playingSource = source("group-2", "addon:2"))
        controller.observePlayback(PlayerFact.Presentation(PresentationProof.DesktopDrawCompleted))
        assertEquals(SeriesMemory("addon:2", "group-2"), controller(saved).seriesMemoryOf("default", episode(3)))
    }

    @Test fun startingARowWithoutABingeGroupClearsTheSeries() {
        for (group in listOf(null, "", "https://media.test/file")) {
            val saved = SavedMemory()
            val controller = controller(saved)
            controller.rememberStartedSource("default", episode(1), source("group-1"))
            controller.rememberStartedSource("default", show("another"), source("group-9"))
            controller.rememberStartedSource("default", episode(2), source(group))
            assertNull(controller.seriesMemoryOf("default", episode(3)))
            assertNull(controller(saved).seriesMemoryOf("default", episode(3)))
            assertNotNull(controller(saved).seriesMemoryOf("default", show("another")))
        }
    }

    @Test fun theOldestSeriesGoFirst() {
        val saved = SavedMemory()
        val controller = controller(saved)
        controller.rememberStartedSource("default", show("first"), source("group"))
        controller.rememberStartedSource("default", show("second"), source("group"))
        controller.rememberStartedSource("default", show("first"), source("group"))
        repeat(SeriesMemoryBook.MAX_SERIES - 1) { controller.rememberStartedSource("default", show("show-$it"), source("group")) }
        val restarted = controller(saved)
        assertNull(restarted.seriesMemoryOf("default", show("second")))
        assertNotNull(restarted.seriesMemoryOf("default", show("first")))
        assertNotNull(restarted.seriesMemoryOf("default", show("show-${SeriesMemoryBook.MAX_SERIES - 2}")))
    }

    @Test fun longNamesStayWithinTheStoredLength() {
        val saved = SavedMemory()
        val controller = controller(saved)
        repeat(SeriesMemoryBook.MAX_SERIES) { controller.rememberStartedSource("default", show("show-$it"), source("g".repeat(110) + it)) }
        assertTrue(saved.raw!!.length <= SeriesMemoryBook.MAX_LENGTH)
        val restarted = controller(saved)
        assertNull(restarted.seriesMemoryOf("default", show("show-0")))
        assertNotNull(restarted.seriesMemoryOf("default", show("show-${SeriesMemoryBook.MAX_SERIES - 1}")))
    }

    @Test fun anUnreadableRecordStartsEmpty() {
        val saved = SavedMemory("{broken")
        val controller = controller(saved)
        assertNull(controller.seriesMemoryOf("default", episode(1)))
        controller.rememberStartedSource("default", episode(1), source("group-1"))
        assertNotNull(controller(saved).seriesMemoryOf("default", episode(2)))
    }
}

internal class SavedMemory(var raw: String? = null) : SourceMemoryStore {
    override fun read(): String? = raw
    override fun write(value: String) { raw = value }
}

internal val seriesEpisode = Card(MediaIdentity("show:1:1", "series", emptyList(), episode = EpisodeCoordinates("aired", 1, 1)),
    provider_id = "catalog", title = "Episode 1", badges = emptyList(), parent_identity = MediaIdentity("show", "series", emptyList()))

internal fun savedSeriesMemory(vararg profiles: String) = SavedMemory().also { saved ->
    val book = SeriesMemoryBook(saved)
    profiles.forEach { book.remember(it, seriesEpisode, SeriesMemory("addon", "group")) }
}

internal fun SavedMemory.remembers(profile: String) = SeriesMemoryBook(this).entry(profile, seriesEpisode) != null
