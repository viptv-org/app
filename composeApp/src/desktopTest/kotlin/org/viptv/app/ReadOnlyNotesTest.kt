package org.viptv.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.connection.xtreamReadOnly
import org.viptv.app.features.settings.vodMatchesReadOnly
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.parentLockedNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class ReadOnlyNotesTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private class Section(val name: String, val slug: String, val first: String, val offer: String, val ownerOnly: String)

    private class SectionOn(val section: Section, val surface: TestSurface) {
        override fun toString() = "${section.slug} $surface"
    }

    private val sources = Section("Source integrations", "sources", "Harbor TV", "Add Xtream account", xtreamReadOnly)
    private val sections = listOf(Section("VOD matches", "matches", "The Glass Harbour", "Match title", vodMatchesReadOnly), sources)
        .flatMap { section -> settingsLayouts.map { SectionOn(section, it) } }

    private fun open(section: Section, surface: TestSurface, viewer: SettingsViewer, check: SettingsReadsPage.() -> Unit) =
        SettingsReadsPage(surface, images, section.name, SettingsReadsServer().signedInAs(viewer)).use { page -> with(page) {
            knowsTheViewer()
            until("the list") { shows(section.first) }
            frames(20)
            capture("${section.slug}-${viewer.name.lowercase()}")
            check()
        } }

    private fun SettingsReadsPage.said() = listOf(vodMatchesReadOnly, xtreamReadOnly, parentLockedNote)
        .associateWith { note -> labels().count { note in it } }.filterValues { it > 0 }

    private fun SettingsReadsPage.offers(text: String) = nodes().any {
        it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsProperties.Disabled) && text in label(it)
    }

    @Test @Each("sections") fun aMemberReadsOnceWhoMayChangeIt(on: SectionOn) = open(on.section, on.surface, SettingsViewer.Member) {
        assertEquals(mapOf(on.section.ownerOnly to 1), said(), "$on: ${labels()}")
        assertFalse(offers(on.section.offer), "$on: a change is offered that the server refuses")
    }

    @Test @Each("sections") fun aLockedProfileReadsOnceHowToUnlock(on: SectionOn) = open(on.section, on.surface, SettingsViewer.Locked) {
        assertEquals(mapOf(parentLockedNote to 1), said(), "$on: ${labels()}")
        assertFalse(offers(on.section.offer), "$on: a change is offered that the server refuses")
    }

    @Test @Each("sections") fun whoeverMayChangeItReadsNoNote(on: SectionOn) = open(on.section, on.surface, SettingsViewer.Owner) {
        assertEquals(emptyMap(), said(), "$on: ${labels()}")
        assertTrue(offers(on.section.offer), "$on: nothing can be changed: ${labels()}")
    }

    private val readers = listOf(SettingsViewer.Member to xtreamReadOnly, SettingsViewer.Locked to parentLockedNote)

    @Test @Each("readers") fun aConnectionOnTvSaysTheSame(reader: Pair<SettingsViewer, String>) = open(sources, Surfaces.tv, reader.first) {
        activate(sources.first)
        until("the connection") { shows("Sync now") }
        frames(20)
        capture("connection-${reader.first.name.lowercase()}")
        assertEquals(mapOf(reader.second to 1), said(), "${labels()}")
        assertFalse(offers("Sync now"), "a sync is offered that the server refuses")
    }
}
