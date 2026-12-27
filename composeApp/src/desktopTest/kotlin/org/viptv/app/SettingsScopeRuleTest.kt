package org.viptv.app

import org.viptv.app.connection.PreferencesSnapshot
import org.viptv.app.connection.Profile
import org.viptv.app.features.settings.SettingsRow
import org.viptv.app.features.settings.SettingsScope
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.features.settings.listed
import org.viptv.app.features.settings.listedTvSection
import org.viptv.app.features.settings.passkeysSection
import org.viptv.app.features.settings.tvSettingsGroups
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.Screen
import org.viptv.app.state.SettingsPage
import org.viptv.app.state.openGatewaysLink
import org.viptv.app.state.settingsSectionListed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SettingsScopeRuleTest {
    private val local = ApplicationState(localMode = true, screen = Screen.Settings, selectedProfile = "default",
        profiles = listOf(Profile("default", "Viewer", null)), preferences = PreferencesSnapshot())

    @Test fun everyRowStatesItsScopeAndServerRowsNeedAnAccount() {
        val serverRows = SettingsRow.entries.filter { it.scope == SettingsScope.Server }.toSet()
        assertEquals(setOf(SettingsRow.Account, SettingsRow.HouseholdPin, SettingsRow.Devices, SettingsRow.AddDevice, SettingsRow.VodMatches,
            SettingsRow.Gateways, SettingsRow.ChangeServer, SettingsRow.DeleteAccount, SettingsRow.ImportFromStremio), serverRows)
        for (row in SettingsRow.entries) {
            assertEquals(row.scope == SettingsScope.Device, row.scope.listed(localMode = true), row.label)
            assertTrue(row.scope.listed(localMode = false), row.label)
        }
    }

    @Test fun everyTvSectionStatesItsScopeAndGroupsStayWhole() {
        val server = TvSettingsSection.entries.filter { it.scope == SettingsScope.Server }.toSet()
        assertEquals(setOf(TvSettingsSection.VodMatches, TvSettingsSection.Gateways, TvSettingsSection.ChangeServer), server)
        for (section in TvSettingsSection.entries) {
            assertEquals(section.scope == SettingsScope.Device, section.scope.listed(localMode = true), section.label)
            assertTrue(section.scope.listed(localMode = false), section.label)
        }
        val groups = tvSettingsGroups(changeServer = true, localMode = true)
        assertTrue(groups.isNotEmpty())
        assertTrue(groups.all { (_, sections) -> sections.isNotEmpty() }, "a group with no listed page shows no heading")
        val listed = groups.flatMap { it.second }
        assertTrue(listed.none { it.scope == SettingsScope.Server })
        assertEquals(listOf("Profile", "Switch profile", "Parental controls", "Playback", "Subtitles & audio", "Account", "Add-ons",
            "Source integrations", "Sign out", "Display", "About"), listed.map { it.label })
        for (section in server) {
            assertFalse(section in listed, section.label)
            val fallback = listedTvSection(section.label, localMode = true)
            assertNotEquals(section, fallback)
            assertTrue(fallback.scope.listed(localMode = true))
        }
        for (section in TvSettingsSection.entries.filter { it.scope == SettingsScope.Device }) {
            val opens = if (section.leavesSettings) TvSettingsSection.Playback else section
            assertEquals(opens, listedTvSection(section.label, localMode = true), section.label)
        }
        assertEquals(TvSettingsSection.Playback, listedTvSection(null, localMode = true))
    }

    @Test fun pagesAndLinksIntoServerPagesAreHiddenLocally() {
        for (key in listOf("Household PIN", "Add a device", "Devices", "Gateways", "VOD matches", "Account", "Delete account",
            "Import from Stremio", "Password", passkeysSection))
            assertFalse(SettingsPage(key).listed(localMode = true), "'$key' is hidden without an account")
        assertTrue(SettingsPage("Open-source licences").listed(localMode = true))
        assertTrue(SettingsPage("Source integrations").listed(localMode = true))
        assertTrue(SettingsPage("Sign out").listed(localMode = true), "the row reads Change connection without an account")
        assertTrue(SettingsPage(null).listed(localMode = true))
        for (key in listOf("Household PIN", "Add a device", "Devices", "Gateways", "VOD matches", "Account", "Password"))
            assertTrue(SettingsPage(key).listed(localMode = false), "'$key' is listed with an account")
        assertFalse(local.settingsSectionListed("Gateways"))
        assertTrue(local.copy(localMode = false).settingsSectionListed("Gateways"))
    }

    @Test fun theGatewaysLinkExistsOnlyWithAnAccount() {
        for ((localMode, expected) in listOf(true to false, false to true)) {
            val fixture = LocalSetupFixture()
            val controller = fixture.controller().also {
                it.mutable.value = local.copy(localMode = localMode)
            }
            try {
                assertEquals(expected, controller.openGatewaysLink() != null, "localMode=$localMode")
            } finally { fixture.close(controller) }
        }
    }
}
