package org.viptv.app.state

import org.viptv.app.features.settings.SettingsRow
import org.viptv.app.features.settings.SettingsScope
import org.viptv.app.features.settings.listed
import org.viptv.app.features.settings.licenceSection
import org.viptv.app.features.settings.passkeysSection

data class SettingsPage(val section: String? = null, val subpage: Boolean = false) {
    internal fun listed(localMode: Boolean): Boolean {
        val key = section ?: return true
        val row = SettingsRow.entries.firstOrNull { it.key == (openedFrom ?: key) } ?: return true
        return row.scope.listed(localMode)
    }

    internal val openedFrom: String? get() = when (section) {
        "Password", passkeysSection, newRecoveryCodeSection -> SettingsRow.Account.key
        licenceSection -> SettingsRow.About.key
        else -> null
    }

    fun laidOut(compact: Boolean, root: String? = null) = copy(subpage = compact && section != null && section != root)

    fun parent(): SettingsPage? = openedFrom?.let { copy(section = it) } ?: SettingsPage().takeIf { subpage }
}

internal fun ApplicationState.settingsSectionListed(section: String?): Boolean = SettingsPage(section).listed(localMode)
