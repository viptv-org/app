package org.viptv.app

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import org.junit.Rule
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.guardrails.TestTimeout
import org.viptv.app.state.openParentTitles
import kotlin.test.Test

@TestTimeout(300)
class SettingsReadsCanBeAskedAgainTest {
    @get:Rule val uiThread = UiThreadRule()
    @get:Rule val images = DeterministicImageLoaderRule()

    private fun SettingsReadsPage.askAgain(page: String, way: String = "Retry"): String? = try {
        settled()
        val ask = button { it.startsWith(way) }
        if (ask == null) "$page: nothing asks again after a failed read, it shows ${labels().takeLast(20)}"
        else {
            val before = server.asked.size
            press(label(ask))
            until("$page to ask again") { server.asked.size > before }
            settled()
            "$page: the second failure cannot be asked again".takeIf { button { it.startsWith(way) } == null }
        }
    } catch (missing: AssertionError) { "$page: ${missing.message}" } catch (missing: IllegalStateException) { "$page: ${missing.message}" }

    @Test fun everyPageThatReadsCanAskAgainAfterAFailure() = onEverySettingsLayout { surface ->
        SettingsReadsPage(surface, images, "About", SettingsReadsServer().apply { down = true }).use { page ->
            page.settled()
            reportSettingsProblems(settingsPages(surface, SettingsPageKind.Reads).mapNotNull { name -> page.open(name); page.askAgain(name) })
        }
    }

    @Test fun theOtherPagesReadNothing() = onEverySettingsLayout { surface ->
        SettingsReadsPage(surface, images, "About").use { page ->
            page.settled()
            reportSettingsProblems(settingsPages(surface, SettingsPageKind.ReadsNothing).mapNotNull { name ->
                val before = page.server.asked.size
                page.open(name)
                page.settled()
                val asked = page.server.asked.snapshot().drop(before).filterNot { it == "GET $ACCOUNT" }
                "$name reads $asked, so it belongs with the pages that can ask again".takeIf { asked.isNotEmpty() }
            })
        }
    }

    @Test fun thePagesBehindAPageCanAskAgainToo() = onEverySettingsLayout { surface ->
        fun behind(name: String, way: String = "Retry", section: String, open: SettingsReadsPage.() -> Unit) =
            SettingsReadsPage(surface, images, section).use { page ->
                page.settled()
                page.server.down = true
                page.open()
                page.askAgain(name, way)
            }
        reportSettingsProblems(listOfNotNull(
            behind("Approved titles", way = if (surface.television) "Retry" else "Refresh approved titles", section = "Parental controls") {
                controller.mutable.value = state.copy(parentSettings = kidsHousehold)
                controller.openParentTitles("1")
            },
            behind("Live TV organizer", way = "Refresh", section = "Source integrations") {
                press(if (surface.television) "Manage Live TV categories & lineups" else "Organize live channels")
            },
            if (surface.television) behind("Devices & sessions", section = "Account") {
                controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "sam", "Sam", "owner"))
                frames(4)
                press(label(checkNotNull(button { it.startsWith("Devices & sessions") })))
            } else behind("Gateway access", section = "Gateways") {
                press("Access")
                settled()
                capture("gateway-access-failed")
            }))
    }

    @Test fun theRemoteReachesTheWayToAskAgainWithItsKeys() =
        SettingsReadsPage(Surfaces.tv, images, "About", SettingsReadsServer().apply { down = true }).use { page ->
            page.settled()
            reportSettingsProblems(settingsPages(Surfaces.tv, SettingsPageKind.Reads).mapNotNull { name ->
                page.open(name)
                page.settled()
                val stops = page.stops()
                "$name: the keys stop on $stops, not on a Retry".takeIf { stops.none { it.startsWith("Retry") } }
            })
        }

    private fun SettingsReadsPage.stops(): Set<String> {
        val sidebar = TvSettingsSection.entries.map { it.label }.toSet()
        if (focused().any { it in sidebar }) move(Key.DirectionRight, FocusDirection.Right)
        val stops = linkedSetOf<String>()
        repeat(12) { move(Key.DirectionUp, FocusDirection.Up) }
        repeat(20) {
            stops += focused()
            move(Key.DirectionDown, FocusDirection.Down)
        }
        return stops
    }
}
