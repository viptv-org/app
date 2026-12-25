package org.viptv.app

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import org.junit.Rule
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.guardrails.TestTimeout
import kotlin.test.Test
import kotlin.test.assertTrue

@TestTimeout(180)
class TvSettingsWholeTitleTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val surfaces = listOf(Surfaces.tv, Surfaces.tvLargeText)
    private val sections = TvSettingsSection.entries.filterNot { it.leavesSettings }

    private fun SettingsReadsPage.intoThePage(section: String) {
        frames(4)
        until("the end of the reads") { !state.busy }
        frames(40)
        if (focused() == listOf(section)) move(Key.DirectionRight, FocusDirection.Right)
        frames(40)
    }

    private fun SemanticsNode.cut() = size.height - boundsInRoot.height

    private fun SettingsReadsPage.cutHeading(text: String): String? {
        val heading = nodes().filter { label(it) == text && !it.config.contains(SemanticsActions.OnClick) }.maxByOrNull { it.size.height }
            ?: return "$surface: no heading $text, it shows ${labels().takeLast(20)}"
        return "$surface: $text is cut by ${heading.cut()} of ${heading.size.height} with the remote on ${focused()}".takeIf { heading.cut() > 4 }
    }

    @Test fun everyPageOpensWithItsWholeTitle() {
        val problems = surfaces.flatMap { surface ->
            SettingsReadsPage(surface, images, "Playback").use { page ->
                sections.mapNotNull { section ->
                    page.open(section.label)
                    page.intoThePage(section.label)
                    page.capture("title-${section.label.lowercase().replace(' ', '-')}")
                    page.cutHeading(section.label)
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test fun theTitleComesBackWithTheRemote() {
        val problems = surfaces.flatMap { surface ->
            SettingsReadsPage(surface, images, "Playback", SettingsReadsServer().apply {
                connections = List(6) { "Harbor TV ${it + 1}" }
            }).use { page ->
                listOf("Playback", "Source integrations").mapNotNull { section ->
                    page.open(section)
                    page.intoThePage(section)
                    val first = page.focused()
                    repeat(6) { page.move(Key.DirectionDown, FocusDirection.Down) }
                    page.frames(40)
                    assertTrue(page.cutHeading(section) != null, "$surface: $section does not scroll with the remote on ${page.focused()}")
                    repeat(6) { page.move(Key.DirectionUp, FocusDirection.Up) }
                    page.frames(40)
                    if (page.focused() == first) page.cutHeading(section)
                    else "$surface: the remote is on ${page.focused()} in $section, not back on $first"
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }

    @Test fun sourceIntegrationsOpenAtTheTopForAnyNumberOfAccounts() {
        val problems = surfaces.flatMap { surface ->
            (1..6).flatMap { count ->
                SettingsReadsPage(surface, images, "Source integrations", SettingsReadsServer().apply {
                    connections = List(count) { "Harbor TV ${it + 1}" }
                }).use { page ->
                    page.until("the accounts") { page.focused().any { it.contains("Harbor TV 1") } }
                    page.intoThePage("Source integrations")
                    if (count == 2) page.capture("sources-loaded")
                    listOf("Source integrations", "IPTV & Xtream accounts").mapNotNull { page.cutHeading(it) }.map { "$count accounts, $it" }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", prefix = "\n"))
    }
}
