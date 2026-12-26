package org.viptv.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.junit.runner.RunWith
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.MutationKind
import org.viptv.app.state.changeKidsPolicy
import org.viptv.app.state.refreshAddons
import org.viptv.app.state.saveProfileKids
import org.viptv.app.state.saveProfileName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(300)
@RunWith(CaseRunner::class)
internal class SettingsProgressLabelsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()
    private val layouts = settingsLayouts

    private val writing = Regex("\\b(?!Loading|Getting|Reading|Waiting|Refreshing)[A-Z][a-z]+ing\\b[^.]*…")

    private val failing = Regex("[Tt]ry again|[Cc]ould not|(?<!Pairing )[Uu]navailable")

    private fun SettingsReadsPage.writes() = labels().filter(writing::containsMatchIn)

    private fun SettingsReadsPage.installButtons() = nodes().filter { it.config.contains(SemanticsActions.OnClick) }.map(::label)
        .filter { it == "Install" || it == "Installing…" }

    private fun SettingsReadsPage.installs() = server.asked.snapshot().count { it == "POST $ADDONS" }

    @Test @Each("layouts") fun aPageThatOnlyLoadsNamesNoWrite(surface: TestSurface) {
        val named = listOf("Add-ons", "Profile", "Parental controls")
        val kidsNotes = mapOf("Profile" to "Open Parental controls to try again.", "Parental controls" to "limits unavailable")
        val households = listOf(
            Triple("grown-up", kidsHousehold.copy(profiles = kidsHousehold.profiles.map { it.copy(kids = false) }), kidsNotes),
            Triple("kids", kidsHousehold, kidsNotes))
        reportSettingsProblems(households.flatMap { (whose, household, notes) ->
            val pages = if (household == kidsHousehold) named - "Add-ons" else (named + settingsPages(surface, SettingsPageKind.Reads)).distinct()
            SettingsReadsPage(surface, images, pages.first(), SettingsReadsServer().apply { holdEverything() }).use { page ->
                page.controller.mutable.value = page.state.copy(profileManagement = household, parentSettings = household)
                pages.flatMap { name ->
                    if (name != pages.first()) {
                        page.server.holdEverything()
                        page.open(name)
                    }
                    val writes = mutableSetOf<String>()
                    val failures = mutableSetOf<String>()
                    if (name !in named) page.frames(20)
                    repeat(if (name in named) 20 else 1) {
                        page.frames(0)
                        writes += page.writes()
                        failures += page.labels().filter(failing::containsMatchIn)
                    }
                    val loading = page.state.busy
                    if (name in named) page.capture("loading-$whose-${name.lowercase().replace(' ', '-')}")
                    page.server.releaseEverything()
                    page.settled()
                    if (name in notes) page.capture("failed-$whose-${name.lowercase().replace(' ', '-')}")
                    listOfNotNull(
                        "$name is not loading".takeIf { name in named && !loading },
                        "$name says $writes while it only loads".takeIf { writes.isNotEmpty() },
                        "$name says $failures before anything failed".takeIf { failures.isNotEmpty() },
                        "$name hides that the read failed".takeIf { notes[name]?.let(page::shows) == false },
                    ).map { "$whose: $it" }
                }
            }
        })
    }

    @Test @Each("layouts") fun installingIsSaidOnlyWhileAnAddonIsBeingInstalled(surface: TestSurface) {
        SettingsReadsPage(surface, images, "Add-ons").use { page ->
            page.until("the list") { page.state.addonsLoaded && !page.state.busy }
            if (surface.compact || surface.television) page.press("Add an add-on")
            page.until("the form") { page.labels().any { it == "Install" } }
            page.frames(40)
            page.type("Add-on", "https://addon.example/manifest.json")
            page.until("an Install to press") { page.button("Install") != null }

            page.server.hold(ADDONS)
            page.controller.refreshAddons()
            page.until("a list that loads again") { page.state.busy }
            page.frames(20)
            page.capture("form-while-the-list-loads")
            assertEquals(emptyList(), page.writes(), "nothing is being installed")
            page.server.release(ADDONS)
            page.settled()

            page.server.hold(ADDON_PREVIEW)
            page.press("Install")
            page.until("the check of the address") { page.writes().any { "Checking" in it } }
            page.frames(4)
            page.capture("form-while-the-address-is-checked")
            assertTrue(page.writes().none { "Installing" in it }, "an address that is only checked is not installed yet: ${page.writes()}")

            page.server.hold(ADDONS)
            page.server.release(ADDON_PREVIEW)
            if (surface.television) {
                page.until("the end of the check") { page.writes().isEmpty() }
                page.frames(4)
                page.key(Key.Enter)
            }
            page.until("the install") { page.shows("Installing…") }
            page.until("the install to reach the server") { page.installs() > 0 }
            page.frames(20)
            page.capture("form-while-the-add-on-installs")
            assertEquals(setOf("Installing…"), page.installButtons().toSet(), "the button says that the add-on is being installed")

            page.server.release(ADDONS)
            page.until("the new add-on") { page.state.addons.any { it.name == "Willow Lane" } && page.writes().isEmpty() }
            page.settled()
            assertEquals(1, page.installs(), "one press installs once")
        }
    }

    @Test fun aSaveOnTvStillSaysSaving() {
        val writes = listOf<Triple<String, String, ApplicationController.() -> Unit>>(
            Triple("Profile", "a new name") { saveProfileName("Samuel", "") },
            Triple("Profile", "the kids limits") { saveProfileKids(parentKids(true), "") },
            Triple("Parental controls", "the kids limits") { changeKidsPolicy("1", parentKids(true)) })
        reportSettingsProblems(writes.mapNotNull { (section, change, write) ->
            SettingsReadsPage(Surfaces.tv, images, section).use { page ->
                page.settled()
                page.controller.mutable.value = page.state.copy(parentSettings = kidsHousehold, profileManagement = kidsHousehold, error = null)
                page.server.holdEverything()
                page.controller.write()
                page.until("a running save") { page.state.busy || page.state.mutations.running(MutationKind.Profile) }
                page.frames(20)
                val shown = page.labels().filter { "…" in it }
                "$section shows $shown while it saves $change".takeIf { shown != listOf("Saving…") }
            }
        })
    }
}
