package org.viptv.app

import java.io.File
import kotlin.test.*

class TvCardNameScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private fun sources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    private fun tvSources() = sources().filter { it.name.startsWith("Tv") }
    private fun path(file: File) = file.relativeTo(root).invariantSeparatorsPath

    private val focusGatedDraw = Regex("""drawWithContent\s*\{\s*if\s*\([^)]*focus""")
    private val logoBranch = Regex("""logo\s*[=!]=\s*null""")
    private val artwork = Regex("""\b(AsyncImage|ImageWithFallback|rememberFallbackImage)\(""")

    private val focusGatedDrawAllowed = mapOf(
        "features/home/TvCatalogCard.kt" to "CardPlayBadge: the play badge is a focus affordance, not a name",
    )

    private val logoBranchAllowed = mapOf(
        "features/home/TvCatalogCard.kt" to "the landscape logo is decoration on the art; TvCardName always draws the text title",
        "features/home/TvBillboardSelection.kt" to "asks for an enriched summary card when the logo or synopsis is missing",
        "features/search/TvSearchChannel.kt" to "the channel tile draws its logo or its name, and the caption under it is always drawn",
    )

    private val artWithoutCardName = mapOf(
        "features/calendar/TvCalendarPreview.kt" to "the preview draws the title under the still, always",
        "features/calendar/TvCalendarRow.kt" to "the row draws the title beside the poster, always",
        "features/details/TvEpisodeCard.kt" to "the episode card draws its title under the still, always",
        "features/entry/TvCreateAccount.kt" to "decorative entry artwork",
        "features/entry/TvSignInChoice.kt" to "decorative entry artwork",
        "features/entry/TvWelcome.kt" to "decorative poster wall",
        "features/history/TvHistoryScreen.kt" to "the history row draws the title beside the still, always",
        "features/live/TvChannelBanner.kt" to "the banner draws the channel name beside the logo, always",
        "features/player/TvPlayerScreen.kt" to "the paused preview frame of the playing title",
        "features/player/TvSeekPreview.kt" to "the seek thumbnail",
        "features/search/TvSearchChannel.kt" to "the channel tile draws its name under the logo, always",
        "features/settings/TvSubtitleSettings.kt" to "the subtitle style preview",
    )

    @Test fun noCaptionIsGatedOnFocus() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val found = sources().filter { it.readText().contains("focusedCaptions") }.map(::path)
        assertEquals(emptyList(), found, "every TV card draws its name; there is no focus-only caption switch")
    }

    @Test fun noTvShelfDropsItsLabels() {
        val found = tvSources().filter { it.readText().contains("showLabels = false") }.map(::path)
        assertEquals(emptyList(), found, "a TV shelf draws TvCatalogCard with its caption, never a label-less MediaCard")
    }

    @Test fun focusGatedDrawingIsOnlyForAffordances() {
        val found = tvSources().filter { focusGatedDraw.containsMatchIn(it.readText()) }.map(::path).toSet()
        assertEquals(emptySet(), found - focusGatedDrawAllowed.keys, "a name never hides until focus; allowlist an affordance with its reason")
        assertEquals(emptySet(), focusGatedDrawAllowed.keys - found, "stale focus-gated allowlist entries")
    }

    @Test fun aLogoNeverReplacesTheTextName() {
        val found = tvSources().filter { logoBranch.containsMatchIn(it.readText()) }.map(::path).toSet()
        assertEquals(emptySet(), found - logoBranchAllowed.keys, "a logo branch must not drop the text title; allowlist it with its reason")
        assertEquals(emptySet(), logoBranchAllowed.keys - found, "stale logo allowlist entries")
    }

    @Test fun everyTvArtworkCarriesAName() {
        val found = tvSources().filter { file ->
            val text = file.readText()
            artwork.containsMatchIn(text) && !text.contains("TvCardName(") && !text.contains("TvCatalogCard(")
        }.map(::path).toSet()
        assertEquals(emptySet(), found - artWithoutCardName.keys,
            "TV artwork goes through TvCatalogCard or TvCardName, or the allowlist says where its name is drawn")
        assertEquals(emptySet(), artWithoutCardName.keys - found, "stale artwork allowlist entries")
    }

    @Test fun theCardNameHasNoHideInput() {
        val name = File(root, "components/TvCardName.kt")
        assertTrue(name.isFile, "components/TvCardName.kt holds the shared TV card name")
        val signature = Regex("""internal fun TvCardName\(([^)]*)\)""").find(name.readText())?.groupValues?.get(1)
            ?: fail("TvCardName.kt declares internal fun TvCardName(")
        for (hide in listOf("visible", "show", "hidden", "hide")) assertFalse(signature.contains(hide, ignoreCase = true),
            "TvCardName takes no '$hide' input: focus changes only the title colour")
    }
}
