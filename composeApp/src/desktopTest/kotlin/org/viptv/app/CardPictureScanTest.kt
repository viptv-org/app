package org.viptv.app

import java.io.File
import kotlin.test.*

class CardPictureScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val pickedByHand = Regex("""landscape\)?\s*\?:\s*[\w.?]*poster|poster\)?\s*\?:\s*[\w.?]*landscape""")

    private val ownArt = mapOf(
        "features/calendar/CalendarRow.kt" to "only asks whether the entry has a picture at all",
        "features/details/DesktopDetailHero.kt" to "a title page draws the title's own background",
        "features/details/SharedTitlePage.kt" to "a shared link carries the title's own background",
        "features/home/DesktopHero.kt" to "a hero is a title, never an episode",
        "features/home/HeroCarousel.kt" to "a hero is a title, never an episode",
        "features/home/PhoneHero.kt" to "a hero is a title, never an episode",
        "features/home/TabletHero.kt" to "a hero is a title, never an episode",
        "features/home/TvHomeBackdrop.kt" to "the resting hero is a title; the focused card goes through rememberPictureChoice",
        "features/live/LiveChannelRow.kt" to "a channel has no episode still",
        "features/live/LiveGuideCells.kt" to "a channel has no episode still",
        "features/live/LivePreview.kt" to "a channel has no episode still",
        "features/player/StartupProgressScreen.kt" to "only asks whether the title has a picture at all",
    )

    @Test fun everyEpisodePictureGoesThroughTheSharedOrder() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val found = root.walkTopDown().filter { it.isFile && it.extension == "kt" && pickedByHand.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        assertEquals(emptySet(), found - ownArt.keys,
            "a card's picture comes from CardPicture or rememberPictureChoice, which fall back from the still to the show's background and the poster")
        assertEquals(emptySet(), ownArt.keys - found, "stale entries")
    }

    @Test fun theScanSeesEveryWayToPickByHand() {
        for (code in listOf("card.landscape ?: card.poster", "(next.landscape ?: next.poster)?.let { }", "card?.landscape ?: card?.poster",
            "entry.card.poster ?: entry.card.landscape", "landscape ?: poster")) assertTrue(pickedByHand.containsMatchIn(code), code)
        for (code in listOf("card.landscape ?: detail?.landscape", "card.poster ?: detail?.poster")) assertFalse(pickedByHand.containsMatchIn(code), code)
    }
}
