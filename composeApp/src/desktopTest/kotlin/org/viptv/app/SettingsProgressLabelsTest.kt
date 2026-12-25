package org.viptv.app

import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.ApplicationController
import org.viptv.app.state.changeKidsPolicy
import org.viptv.app.state.refreshAddons
import org.viptv.app.state.saveProfileKids
import org.viptv.app.state.saveProfileName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@TestTimeout(300)
class SettingsProgressLabelsTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private val writing = Regex("\\b(?!Loading|Getting|Reading|Waiting|Refreshing)[A-Z][a-z]+ing\\b[^.]*…")

    private fun SettingsReadsPage.writes() = labels().filter(writing::containsMatchIn)

    private fun SettingsReadsPage.installs() = server.asked.snapshot().count { it == "POST $ADDONS" }

    @Test fun aPageThatOnlyLoadsNamesNoWrite() = onEverySettingsLayout { surface ->
        val named = listOf("Add-ons", "Profile", "Parental controls")
        val loading = mutableSetOf<String>()
        SettingsReadsPage(surface, images, named.first(), SettingsReadsServer().apply { holdEverything() }).use { page ->
            reportSettingsProblems((named + settingsPages(surface, SettingsPageKind.Reads)).distinct().mapNotNull { name ->
                if (name != named.first()) {
                    page.server.holdEverything()
                    page.open(name)
                }
                page.frames(20)
                if (page.state.busy) loading += name
                if (name in named) page.capture("loading-${name.lowercase().replace(' ', '-')}")
                val writes = page.writes()
                page.server.releaseEverything()
                page.settled()
                "$name says $writes while it only loads".takeIf { writes.isNotEmpty() }
            })
        }
        assertTrue(loading.containsAll(named), "only $loading were loading, not all of $named")
    }

    @Test fun installingIsSaidOnlyWhileAnAddonIsBeingInstalled() = onEverySettingsLayout { surface ->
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
            assertTrue(page.shows("Installing…"), "the add-on is still being installed: ${page.labels()}")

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
                page.until("a running save") { page.state.busy }
                page.frames(20)
                val shown = page.labels().filter { "…" in it }
                "$section shows $shown while it saves $change".takeIf { shown != listOf("Saving…") }
            }
        })
    }
}
