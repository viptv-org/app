package org.viptv.app.state

fun ApplicationController.loadLiveAccountAccess() {
    val state = mutable.value
    if (!state.localMode && state.accountAccess == null) askForAccountAccess()
}

fun ApplicationController.openLiveSetup(section: String) {
    updateState { next -> next.copy(liveSetupReturnFocus = true, settingsEntrySection = section) }
    navigate(Screen.Settings)
}

fun ApplicationController.consumeLiveSetupFocus() {
    if (mutable.value.liveSetupReturnFocus) updateState { next -> next.copy(liveSetupReturnFocus = false) }
}
