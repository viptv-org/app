package org.viptv.app.state

private val PLAYBACK_FLOW_SCREENS = setOf(Screen.Details, Screen.Sources, Screen.Player)

internal fun ApplicationState.flowOrigin(): Screen =
    screen.takeUnless { it in PLAYBACK_FLOW_SCREENS || inPlayerSettings() } ?: detailReturnScreen

internal fun ApplicationState.playerExit(): Screen = when (playerReturn) {
    Screen.Sources -> if (sourceTitle != null) Screen.Sources else pickerExit()
    Screen.Details -> if (detail != null) Screen.Details else detailReturnScreen
    Screen.Player -> detailReturnScreen
    else -> playerReturn
}

internal fun ApplicationState.pickerExit(): Screen =
    if (sourceReturnScreen == Screen.Details && detail != null) Screen.Details
    else sourceReturnScreen.takeUnless { it in PLAYBACK_FLOW_SCREENS } ?: detailReturnScreen

internal fun ApplicationState.withoutPickerReturn(): ApplicationState =
    if (playerReturn == Screen.Sources) copy(playerReturn = pickerExit()) else this

internal fun ApplicationState.keepingPlaybackReturns(before: ApplicationState): ApplicationState {
    val entered = screen == Screen.Player && before.screen != Screen.Player && !before.inPlayerSettings()
    var next = if (entered) copy(playerReturn = before.screen) else this
    if (next.detailReturnScreen in PLAYBACK_FLOW_SCREENS)
        next = next.copy(detailReturnScreen = before.detailReturnScreen.takeUnless { it in PLAYBACK_FLOW_SCREENS } ?: Screen.Home)
    if (next.sourceReturnScreen == Screen.Sources || next.sourceReturnScreen == Screen.Player)
        next = next.copy(sourceReturnScreen = if (next.detail != null) Screen.Details else next.detailReturnScreen)
    if (next.playerSources && next.screen != Screen.Player && !next.inPlayerSettings()) next = next.copy(playerSources = false)
    return next
}
