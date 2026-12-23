package org.viptv.app.watchnext

import android.content.Intent
import androidx.tvprovider.media.tv.TvContractCompat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.viptv.app.awaitState
import org.viptv.app.state.HomeScreenOwner
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class WatchNextDismissedTest {
    private lateinit var tv: WatchNextFixture
    private val mine = HomeScreenOwner("https://watch.example", "account", "1")
    private val theirs = mine.copy(profile = "2")
    private val application = RuntimeEnvironment.getApplication()

    @Before fun start() { tv = WatchNextFixture(); AndroidWatchNext.shelf = tv.shelf }
    @After fun stop() { AndroidWatchNext.shelf = null; tv.close() }

    private fun show(owner: HomeScreenOwner, vararg entries: org.viptv.engine.wire.ContinuationEntry): List<String> {
        tv.shelf.show(owner, watchNextTitles(entries.toList()))
        return tv.provider.titles()
    }

    @Test fun aRemovedCardStaysAwayUntilTheTitleIsWatchedAgain() {
        show(mine, entry(movie("Film"), 20), entry(episode("Show", 3), 10))
        tv.provider.userRemoves("Show")
        assertEquals(listOf("Film"), show(mine, entry(movie("Film"), 20), entry(episode("Show", 3), 10)))
        assertEquals(1, tv.provider.all().size, "the removed card's row is deleted")
        assertEquals(listOf("Film"), show(mine, entry(episode("Show", 4), 10), entry(movie("Film"), 20)), "a new episode alone")
        assertEquals(listOf("Show E4", "Film"), show(mine, entry(episode("Show", 4, 0.3), 40), entry(movie("Film"), 20)))
        assertEquals(listOf("Show E5", "Film"), show(mine, entry(episode("Show", 5), 40), entry(movie("Film"), 20)))
    }

    @Test fun aRemovalIsRememberedPerProfileAndAcrossSwitches() {
        show(mine, entry(movie("Film"), 20))
        tv.provider.userRemoves("Film")
        assertEquals(listOf("Film"), show(theirs, entry(movie("Film"), 20)))
        tv.shelf.clear()
        assertEquals(emptyList(), show(mine, entry(movie("Film"), 20)))
        assertEquals(listOf("Film"), show(mine, entry(movie("Film"), 21)))
    }

    @Test fun theBroadcastDropsTheCardWithoutTheAppOpen() = runBlocking {
        show(mine, entry(movie("Film"), 20), entry(movie("Other"), 10))
        tv.provider.userRemoves("Film")
        WatchNextDismissedReceiver().onReceive(application, Intent(TvContractCompat.ACTION_WATCH_NEXT_PROGRAM_BROWSABLE_DISABLED))
        awaitState(what = "the removed row to go") { tv.provider.all().size == 1 }
        assertEquals(listOf("Other"), show(mine, entry(movie("Film"), 20), entry(movie("Other"), 10)))
    }

    @Test fun aBroadcastAboutACardThatIsStillShownChangesNothing() {
        show(mine, entry(movie("Film"), 20))
        val kept = tv.provider.row("Film").contentKey()
        tv.shelf.collectDismissed()
        assertEquals(listOf("Film"), show(mine, entry(movie("Film"), 20)))
        assertEquals(kept, tv.provider.row("Film").contentKey())
    }

    @Test fun aCardFindsItsTitleOnlyWhileItIsPublished() {
        show(mine, entry(episode("Show", 3, 0.5), 10))
        val key = tv.provider.row("Show").contentKey()
        assertEquals(mine to 3L, assertNotNull(tv.shelf.find(key)).let { (owner, card) -> owner to card.identity.episode?.episode })
        show(mine, entry(episode("Show", 4), 20))
        assertEquals(4L, assertNotNull(tv.shelf.find(key)).second.identity.episode?.episode)
        assertNull(tv.shelf.find("made-up"))
        tv.shelf.clear()
        assertNull(tv.shelf.find(key))
    }

    @Test fun aRowTheAppDoesNotKnowIsDeleted() {
        show(mine, entry(movie("Film"), 20))
        application.getSharedPreferences("watch_next", 0).edit().clear().commit()
        assertEquals(listOf("Film"), show(mine, entry(movie("Film"), 20)))
        assertEquals(1, tv.provider.all().size)
    }
}
