package org.viptv.app.features.settings

internal data class SettingsGateMessage(val text: String, val failure: Boolean)

internal fun settingsGateMessage(canManage: Boolean, note: String?, error: String?): SettingsGateMessage? = when {
    error != null -> SettingsGateMessage(error, failure = true)
    !canManage && note != null -> SettingsGateMessage(note, failure = false)
    else -> null
}
