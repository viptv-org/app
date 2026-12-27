package org.viptv.app

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import kotlinx.serialization.json.Json
import org.viptv.app.components.OFFLINE_BANNER_TAG
import org.viptv.app.components.NOTICE_UNDO_LABEL
import org.viptv.app.connection.AccountIdentity
import org.viptv.app.features.home.CANCEL_LABEL
import org.viptv.app.features.home.CONTINUE_ROW
import org.viptv.app.features.home.MARK_WATCHED_LABEL
import org.viptv.app.features.home.MY_LIST_ROW
import org.viptv.app.features.continuewatching.REMOVE_CONTINUE_LABEL
import org.viptv.app.features.library.REMOVE_LIBRARY_LABEL
import org.viptv.app.features.settings.TvSettingsSection
import org.viptv.app.features.settings.WATCH_ACTIVITY_CHECKBOX_LABEL
import org.viptv.app.state.ADDON_INSTALL_TARGET
import org.viptv.app.state.ADDON_ORDER_TARGET
import org.viptv.app.state.ALLOW_NEW_ACCOUNTS_TARGET
import org.viptv.app.state.AUDIO_LANGUAGE_TARGET
import org.viptv.app.state.GATEWAY_CHECK_ACTION
import org.viptv.app.state.GATEWAY_DELETE_ACTION
import org.viptv.app.state.GATEWAY_ENABLE_ACTION
import org.viptv.app.state.GATEWAY_SHARE_ACTION
import org.viptv.app.state.MutationTarget
import org.viptv.app.state.PLAYER_SETTINGS_TARGET
import org.viptv.app.state.PROFILE_DELETE
import org.viptv.app.state.PROFILE_KIDS
import org.viptv.app.state.PROFILE_LIMITS
import org.viptv.app.state.PROFILE_RENAME
import org.viptv.app.state.Screen
import org.viptv.app.state.addonTarget
import org.viptv.app.state.addonTrackingTarget
import org.viptv.app.state.continueTarget
import org.viptv.app.state.editProfile
import org.viptv.app.state.gatewayGrantTarget
import org.viptv.app.state.gatewayTarget
import org.viptv.app.state.isFinished
import org.viptv.app.state.liveFavoriteTarget
import org.viptv.app.state.navigate
import org.viptv.app.state.open
import org.viptv.app.state.openSettingsSection
import org.viptv.app.state.preferenceTarget
import org.viptv.app.state.profileAvatarTarget
import org.viptv.app.state.profileMutationTarget
import org.viptv.app.state.refresh
import org.viptv.app.state.saveTarget
import org.viptv.app.state.sourceIntegrationTarget
import org.viptv.app.state.undoTarget
import org.viptv.app.state.watchedTarget
import org.viptv.engine.wire.QueueVisibilityReceipt
import org.viptv.engine.wire.Scope

internal enum class Retries { OnItsOwn, TheControl, InItsMenu, ByHand }

internal class RefusedWrite(val name: String, val by: String, val ask: String, val spot: String, val target: MutationTarget,
    val on: List<TestSurface> = settingsLayouts, val answers: Map<String, String> = emptyMap(),
    val onTv: Retries = Retries.OnItsOwn, val elsewhere: Retries = Retries.OnItsOwn, val menu: RetryApp.() -> Unit = {}, val menuSpot: String = spot, val after: String = spot,
    val leaves: Boolean = false, val onceSaved: Map<String, String> = emptyMap(), val asTheServerHasIt: RetryApp.() -> Boolean = { true }, val player: Boolean = false,
    val open: RetryApp.() -> Unit, val press: RetryApp.() -> Unit) {
    fun retriesOn(surface: TestSurface) = if (surface.television) onTv else elsewhere
}

private const val INTEGRATIONS = "/api/profiles/1/integrations"
private const val FIRST_ADDON = "Quiet Orbit"
private const val NEW_ADDON = "Willow Lane"
private val addonNames = listOf(FIRST_ADDON, "Paper Lantern")
internal const val FIRST_CARD = "Harbor Lights 1"
private const val SECOND_CARD = "Harbor Lights 2"
private const val NOTICE_TOAST = "notice-toast"
private const val FIRST_CHANNEL = "Harbor News 1"
internal const val VISIBILITY = "PUT /api/profiles/1/continue/visibility"
internal const val CORRECTION = "PUT /api/profiles/1/progress/correct"
internal const val PLAYER_PREFERENCES = """{"revision":2,"preferences":{}}"""
internal val firstCard = RetryServer().card("movie", 0)

private val tv = listOf(Surfaces.tv)
private val pointerAndTouch = settingsLayouts - Surfaces.tv

internal val hiddenFromContinue = Json.encodeToString(QueueVisibilityReceipt(Scope("viptv:remote", "account", "1", 1), 1, RetryServer().card("movie", 0).identity, hidden = true))

private val membership = mapOf("GET /api/profiles/1/library/membership" to """{"identities":[],"revision":1,"complete":true}""",
    "DELETE /api/profiles/1/library/movie/movie-0" to "{}")

private fun sharing(on: Boolean) = """{"tracking":true,"capability":"Tracking","events":["player"],"scope_fingerprint":"fp-v1","state":"${if (on) "active" else "not_sharing"}",""" +
    """"dispatch":$on,"profile_id":"1","kids":false,"profile_enabled":true,"consented":$on,"native_overlap_opt_in":false,""" +
    """"consent":{"granted":$on,"stored":$on,"needs_reconsent":false,"covers_current_scope":$on,"scope_fingerprint":null,"native_overlap_opt_in":false},""" +
    """"overlap":{"provider":null,"provider_name":null,"linked":false,"opt_in":false,"dispatch_allowed":true}}"""

private fun addonList(order: List<Int>, names: List<String>) = order.withIndex().joinToString(",", """{"items":[""", """],"next_cursor":null}""") { (place, index) ->
    """{"id":${index + 1},"name":"${names[index]}","enabled":true,"priority":${place + 1}${if (index == 0) ""","tracking":${sharing(false)}""" else ""}}""" }

internal fun addonAnswers(names: List<String>) = mapOf(
    "GET $INTEGRATIONS" to names.withIndex().joinToString(",",
        """{"configuration":{"scope":{"connection_id":"server","account_id":"1","profile_id":"1","revision":1},"mode":"Server","name":"Viewer","browsing_plugin":"stremio","assignments":[${
            names.indices.joinToString(",") { """{"connection_id":"addon:${it + 1}","enabled":["Discovery"]}""" }}]},"connections":[""", "]}") { (index, name) ->
        """{"id":"addon:${index + 1}","plugin_id":"stremio","account_id":"1","name":"$name","enabled":true,"revision":1,"capabilities":["Discovery"]}""" },
    "GET $ADDONS" to addonList(names.indices.toList(), names),
    "GET $SOURCES" to """{"revision":1,"connections":[],"schemas":[{"plugin_id":"source0","name":"Harbor sources","state":"Ready","runtime_enabled":true,"connection_id":"source0"}]}""",
    "PUT $INTEGRATIONS" to "{}", "PUT $ADDONS/order" to "{}", "DELETE $ADDONS/1" to "{}", "POST $ADDONS" to """{"id":3}""",
    "GET /api/iptv/connections" to """{"items":[]}""", "GET /api/iptv/live-default" to "{}",
    "POST $ADDON_PREVIEW" to """{"name":"$NEW_ADDON","tracking":{"tracking":false}}""",
    "PUT /api/profiles/1/addons/1/tracking-consent" to """{"id":1,"profile_id":1,"state":"active","tracking":${sharing(true)}}""")

private val gatewayAnswers = mapOf(
    "GET $GATEWAYS" to """{"items":[{"id":"g0","name":"Harbor transcoder","endpoint":"https://gateway.example/","namespace":"home","priority":100,"enabled":true,"revision":1,"can_manage":true}],"secret_storage_configured":true}""",
    "PATCH $GATEWAYS/g0" to "{}", "GET $GATEWAYS/g0/grants" to """{"items":[{"account_id":2,"enabled":true}]}""", "PUT $GATEWAYS/g0/grants" to "{}")

private fun RetryApp.settings(section: String, shown: String) {
    controller.mutable.value = state.copy(accountIdentity = AccountIdentity("1", "viewer", "Viewer", "owner"), accountRole = "owner",
        manageAccount = true, manageIntegrations = true)
    controller.openSettingsSection(section)
    until(shown) { !state.busy && control(shown) != null }
}

private fun windowsOf(app: RetryApp) = app.scene.semanticsOwners.map { it.getAllSemanticsNodes(true) }.reversed()

private fun SemanticsNode.usable() = config.contains(SemanticsActions.OnClick) && !config.contains(SemanticsProperties.Disabled)

internal fun RetryApp.control(name: String): SemanticsNode? = windowsOf(this).firstNotNullOfOrNull { window ->
    val usable = window.filter { it.usable() }
    fun named(words: String) = listOf(": ", ", ", " ").any { (words + " ").startsWith(name + it) }
    usable.firstOrNull { label(it) == name } ?: usable.lastOrNull { named(label(it)) } ?: usable.lastOrNull { named(label(it).afterTheInitial()) }
}

private fun String.afterTheInitial() = if (getOrNull(1) == ' ') drop(2) else this

internal fun RetryApp.again(): SemanticsNode? = windowsOf(this).flatten()
    .firstOrNull { node -> node.usable() && label(node).let { it == "Retry" || it == "Try again" } && !node.onTheServerBanner() }

private fun SemanticsNode.under(tag: String) = generateSequence(parent) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

private fun SemanticsNode.onTheServerBanner() = under(OFFLINE_BANNER_TAG)

internal fun RetryApp.lines(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(false) }

internal fun RetryApp.says(words: String) = lines().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { words in it.text } }

internal fun RetryApp.reach(name: String) {
    until(name) { control(name) != null }
    if (surface.television) bringRemoteTo(name) { control(name) }
}

private fun RetryApp.bringRemoteTo(name: String, find: () -> SemanticsNode?) {
    fun there() = find()?.config?.getOrNull(SemanticsProperties.Focused) == true
    if (find()?.under(NOTICE_TOAST) == true) repeat(6) { if (!there()) { key(Key.DirectionUp); frames(4) } }
    else repeat(2) { focus(checkNotNull(find())) }
    check(there()) { "the remote cannot reach $name, it is on ${focused()}" }
}

internal fun RetryApp.tap(name: String) = press(name) { control(name) }

internal fun RetryApp.pressAgain() = press("Retry") { again() }

private fun RetryApp.press(name: String, find: () -> SemanticsNode?) {
    until(name) { find() != null }
    if (surface.television) { bringRemoteTo(name, find); key(Key.Enter) }
    else checkNotNull(find()).config[SemanticsActions.OnClick].action!!.invoke()
    frames(4)
}

internal fun RetryApp.type(text: String) {
    fun field() = windowsOf(this).firstNotNullOfOrNull { window -> window.firstOrNull { it.config.contains(SemanticsActions.SetText) } }
    until("a text field") { field() != null }
    field()!!.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
    frames(4)
}

@OptIn(InternalComposeUiApi::class)
private fun RetryApp.hold(opens: String) {
    scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyDown))
    until(opens) { control(opens) != null }
    scene.sendKeyEvent(KeyEvent(Key.DirectionCenter, KeyEventType.KeyUp))
    frames(10)
}

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
internal fun RetryApp.openTitleMenu(title: String) {
    reach(title)
    when {
        // The menu takes the key's release here, while Android also ends the press on the card behind it.
        surface.television -> { control(SECOND_CARD)?.let(::focus); reach(title); hold(CANCEL_LABEL) }
        surface.pointer -> {
            val point = checkNotNull(control(title)).boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Move, point, type = PointerType.Mouse)
            scene.sendPointerEvent(PointerEventType.Press, point, type = PointerType.Mouse, buttons = PointerButtons(isSecondaryPressed = true))
            scene.sendPointerEvent(PointerEventType.Release, point, type = PointerType.Mouse, buttons = PointerButtons())
            until("the title menu") { control(CANCEL_LABEL) != null }
        }
        else -> { tap("More actions"); until("the title menu") { control(CANCEL_LABEL) != null } }
    }
    frames(20)
}

internal fun RetryApp.openHistoryMenu(title: String = FIRST_CARD) {
    if (surface.television) { control(SECOND_CARD)?.let(::focus); reach(title); hold(CANCEL_LABEL) }
    else tap("History actions")
    frames(20)
}

internal fun RetryApp.list(screen: Screen, title: String = FIRST_CARD) {
    controller.navigate(screen)
    until(title) { !state.busy && control(title) != null }
    frames(30)
}

private fun RetryApp.manageAddon() { reach(FIRST_ADDON); hold("Move down") }

private fun RetryApp.gatewaySwitch(index: Int) {
    val switches = nodes().filter { it.config.contains(SemanticsProperties.ToggleableState) && it.usable() }
    switches[index].config[SemanticsActions.OnClick].action!!.invoke()
    frames(4)
}

private fun addonWrite(name: String, by: String, ask: String, spot: String, target: MutationTarget, on: List<TestSurface> = settingsLayouts,
    onTv: Retries = Retries.OnItsOwn, elsewhere: Retries = Retries.OnItsOwn, after: String = spot, section: String = "Add-ons",
    shown: String = FIRST_ADDON, leaves: Boolean = false, onceSaved: Map<String, String> = emptyMap(), open: RetryApp.() -> Unit = {}, press: RetryApp.() -> Unit) =
    RefusedWrite(name, by, ask, spot, target, on, answers = addonAnswers(addonNames), onTv = onTv, elsewhere = elsewhere, after = after, leaves = leaves, onceSaved = onceSaved,
        open = { settings(section, shown); open() }, press = press)

private fun gatewayWrite(name: String, by: String, spot: String, action: String, on: List<TestSurface>,
    ask: String = "PATCH $GATEWAYS/g0", leaves: Boolean = false, open: RetryApp.() -> Unit = {}, press: RetryApp.() -> Unit) =
    RefusedWrite(name, by, ask, spot, gatewayTarget("g0", action), on, answers = gatewayAnswers, leaves = leaves,
        open = { settings(if (surface.television) TvSettingsSection.Gateways.label else "Gateways", "Check capacity"); open() }, press = press)

private fun profileForm(name: String, by: String, ask: String, action: String, row: String, save: String, leaves: Boolean = false,
    fill: RetryApp.() -> Unit = {}) = RefusedWrite(name, by, ask, save, profileMutationTarget(action), answers = mapOf("PATCH /api/profiles/1" to "{}"),
    onTv = Retries.ByHand, elsewhere = Retries.ByHand, after = row, leaves = leaves,
    open = { settings("Profile", row); tap(row); fill() }) { tap(save) }

private val installed = addonAnswers(addonNames + NEW_ADDON).filterKeys { it == "GET $INTEGRATIONS" || it == "GET $ADDONS" }
private val movedDown = mapOf("GET $ADDONS" to addonList(listOf(1, 0), addonNames))

internal val refusedWrites: List<RefusedWrite> = listOf(
    RefusedWrite("My List on a title's page", "toggleFavorite", "PUT /api/profiles/1/library", "Add to My List", saveTarget(RetryServer().card("movie", 0)),
        answers = membership, onTv = Retries.TheControl, after = "My List",
        open = { controller.open(server.card("movie", 0)); until("the title") { !state.busy && control("Add to My List") != null } }) { tap("Add to My List") },
    RefusedWrite("My List from a title's menu", "toggleFavorite", "PUT /api/profiles/1/library", FIRST_CARD, saveTarget(RetryServer().card("movie", 0)),
        answers = membership, onTv = Retries.OnItsOwn, menu = { openTitleMenu(FIRST_CARD) }, menuSpot = "Add to My List",
        open = { list(Screen.Home) }) { openTitleMenu(FIRST_CARD); tap("Add to My List") },
    RefusedWrite("Remove on the My List page", "removeFromMyList", "DELETE /api/profiles/1/library", FIRST_CARD, saveTarget(RetryServer().card("movie", 0)),
        answers = membership, onTv = Retries.OnItsOwn, leaves = true,
        open = { list(Screen.Library) }) { openTitleMenu(FIRST_CARD); tap(REMOVE_LIBRARY_LABEL); until("the question") { control("Remove") != null }; tap("Remove") },
    RefusedWrite("Allow new accounts", "setAllowNewAccounts", "PATCH /api/auth/admin/settings", "Allow new accounts", ALLOW_NEW_ACCOUNTS_TARGET,
        on = pointerAndTouch, answers = mapOf("PATCH /api/auth/admin/settings" to """{"registration_enabled":false}"""),
        open = { settings("Account", "Allow new accounts") }) { tap("Allow new accounts") },
    RefusedWrite("The avatar on the profile settings", "setSelectedProfileAvatar", "PATCH /api/profiles/1", "Avatar", profileAvatarTarget("1"),
        answers = mapOf("PATCH /api/profiles/1" to "{}"), open = { settings("Profile", "Avatar") }) { tap("Avatar"); pickAvatar() },
    RefusedWrite("The avatar on the profile editor", "setProfileAvatar", "PATCH /api/profiles/1", "Change avatar", profileAvatarTarget("1"),
        answers = mapOf("PATCH /api/profiles/1" to "{}"),
        open = { controller.editProfile("1"); until("the editor") { control("Change avatar") != null } }) { tap("Change avatar"); pickAvatar() },
    RefusedWrite("The Kids profile switch", "saveProfileKids", "PUT /api/profiles/1/kids", "Kids profile", profileMutationTarget(PROFILE_KIDS),
        open = { settings("Profile", "Maturity limit") }) { tap("Kids profile") },
    RefusedWrite("The household PIN for the Kids profile switch", "saveProfileKids", "POST /api/parent/unlock", "Continue", profileMutationTarget(PROFILE_KIDS),
        answers = mapOf("POST /api/parent/unlock" to "{}"), onTv = Retries.ByHand, elsewhere = Retries.ByHand, after = "Kids profile",
        open = {
            server.household = parentFixture(unlocked = false)
            settings("Profile", "Maturity limit")
            tap("Kids profile")
            until("the question") { shows("Turn on Kids profile") }
            type("4826")
        }) { tap("Continue") },
    profileForm("The name on the profile settings", "saveProfileName", "PATCH /api/profiles/1", PROFILE_RENAME, "Name", "Save") { type("Robin") },
    profileForm("The maturity limit on the profile settings", "saveProfileKids", "PUT /api/profiles/1/kids", PROFILE_LIMITS, "Maturity limit", "Save"),
    profileForm("Deleting the profile from its settings", "deleteSelectedProfile", "DELETE /api/profiles/1", PROFILE_DELETE, "Delete profile", "Delete profile", leaves = true),
    addonWrite("The order of the add-ons", "reorderAddons", "PUT $ADDONS/order", "Move $FIRST_ADDON down", ADDON_ORDER_TARGET, on = pointerAndTouch, onceSaved = movedDown,
        open = { tap("Reorder") }) { tap("Move $FIRST_ADDON down") },
    addonWrite("The order of the add-ons on TV", "reorderAddons", "PUT $ADDONS/order", "Move down", ADDON_ORDER_TARGET, on = tv, onTv = Retries.ByHand, after = "Move up", onceSaved = movedDown,
        open = { manageAddon() }) { tap("Move down") },
    addonWrite("Sharing watch activity", "setAddonTrackingConsent", "PUT /api/profiles/1/addons/1/tracking-consent", WATCH_ACTIVITY_CHECKBOX_LABEL,
        addonTrackingTarget("addon:1"), on = pointerAndTouch, open = { tap(FIRST_ADDON) }) { tap(WATCH_ACTIVITY_CHECKBOX_LABEL) },
    addonWrite("Sharing watch activity on TV", "setAddonTrackingConsent", "PUT /api/profiles/1/addons/1/tracking-consent", "Allow watch activity",
        addonTrackingTarget("addon:1"), on = tv, after = "Turn off watch activity", open = { manageAddon() }) { tap("Allow watch activity") },
    gatewayWrite("A gateway on or off", "setGatewayEnabled", "", GATEWAY_ENABLE_ACTION, on = pointerAndTouch) { gatewaySwitch(0) },
    gatewayWrite("A gateway on or off on TV", "setGatewayEnabled", "Harbor transcoder", GATEWAY_ENABLE_ACTION, on = tv) { tap("Harbor transcoder") },
    gatewayWrite("A gateway for every account", "setGatewaySharing", "", GATEWAY_SHARE_ACTION, on = pointerAndTouch) { gatewaySwitch(1) },
    gatewayWrite("Access to a gateway", "revokeGatewayAccess", "Revoke", gatewayGrantTarget(2), on = pointerAndTouch, ask = "PUT $GATEWAYS/g0/grants", leaves = true,
        open = { tap("Access") }) { tap("Revoke"); until("the question") { shows("Revoke access?") }; tap("Revoke") },
    RefusedWrite("A favourite channel", "toggleLiveFavorite", "PUT /api/profiles/1/live/channel-0/favorite", "Favourite channel", liveFavoriteTarget("channel-0"), after = "favourite channel",
        answers = mapOf("PUT /api/profiles/1/live/channel-0/favorite" to """{"channel_ids":["channel-0"]}"""),
        open = { controller.navigate(Screen.Live); until("the channels") { !state.busy && control("Favourite channel") != null } }) { tap("Favourite channel") },
    RefusedWrite("A favourite channel from the TV guide", "toggleLiveFavorite", "PUT /api/profiles/1/live/channel-0/favorite", FIRST_CHANNEL, liveFavoriteTarget("channel-0"), on = tv,
        answers = mapOf("PUT /api/profiles/1/live/channel-0/favorite" to """{"channel_ids":["channel-0"]}"""),
        onTv = Retries.InItsMenu, menu = { openChannelMenu() }, menuSpot = "Favourite channel",
        open = {
            controller.navigate(Screen.Live)
            until("the channels") { !state.busy && control("Full guide") != null }
            tap("Full guide")
            until("the guide") { control("Show preview") != null }
        }) { openChannelMenu(); tap("Favourite channel") },
    addonWrite("Installing an add-on", "installAddon", "POST $ADDONS?", "Install", addonTarget(ADDON_INSTALL_TARGET), on = pointerAndTouch,
        elsewhere = Retries.ByHand, onceSaved = installed, open = {
            if (surface.compact) tap("Add an add-on")
            type("https://addons.example/manifest.json")
        }) { tap("Install") },
    addonWrite("Installing an add-on on TV", "installAddon", "POST $ADDONS?", "Install", addonTarget(ADDON_INSTALL_TARGET), on = tv,
        onTv = Retries.ByHand, leaves = true, open = {
            tap("Add an add-on")
            type("https://addons.example/manifest.json")
            tap("Install")
            until("the question") { shows("Install this add-on?") }
        }) { until("the remote on Install") { focused() == listOf("Install") }; key(Key.Enter); frames(4) },
    addonWrite("An add-on on or off", "toggleAddon", "PUT $INTEGRATIONS", FIRST_ADDON, addonTarget("addon:1")) {
        tap(if (surface.television) FIRST_ADDON else "Enable $FIRST_ADDON for this profile") },
    addonWrite("Removing an add-on", "removeAddon", "DELETE $ADDONS/1", FIRST_ADDON, addonTarget("addon:1"), leaves = true) {
        if (surface.television) { manageAddon(); tap("Remove add-on") } else tap("Remove")
        until("the question") { shows("Remove $FIRST_ADDON?") }
        tap("Remove")
    },
    addonWrite("Removing a source", "removeSourceIntegration", "DELETE $SOURCES/source0", "Remove", sourceIntegrationTarget("source0"), leaves = true, section = "Source integrations", shown = "Remove") {
        tap("Remove")
        until("the question") { shows("Remove Harbor sources?") }
        tap("Remove")
    },
    gatewayWrite("Checking a gateway", "checkGateway", "Check capacity", GATEWAY_CHECK_ACTION, on = settingsLayouts, ask = "POST $GATEWAYS/g0/check", leaves = true) {
        tap("Check capacity") },
    gatewayWrite("Deleting a gateway", "deleteGateway", "Delete", GATEWAY_DELETE_ACTION, on = pointerAndTouch,
        ask = "DELETE $GATEWAYS/g0", leaves = true) { tap("Delete"); until("the question") { shows("Delete Harbor transcoder?") }; tap("Delete") },
    leavingContinueWatching("Leaving Continue Watching") { list(Screen.ContinueWatching) },
    leavingContinueWatching("Leaving Continue Watching on Home") { openHomeWithContinueWatching() },
    RefusedWrite("Undo on Continue Watching", "undoRemoveFromContinueWatching", VISIBILITY, "Continue Watching", undoTarget(CONTINUE_ROW, firstCard),
        answers = mapOf(VISIBILITY to hiddenFromContinue), leaves = true, asTheServerHasIt = { control(FIRST_CARD) == null },
        open = { list(Screen.ContinueWatching); removeFirstCard(REMOVE_CONTINUE_LABEL) }) { tap(NOTICE_UNDO_LABEL) },
    RefusedWrite("Undo on My List", "undoMyListRemoval", "PUT /api/profiles/1/library", "My List", undoTarget(MY_LIST_ROW, firstCard),
        answers = membership, leaves = true, asTheServerHasIt = { control(FIRST_CARD) == null },
        open = { list(Screen.Library); removeFirstCard(REMOVE_LIBRARY_LABEL) }) { tap(NOTICE_UNDO_LABEL) },
    RefusedWrite("Watched from a title's menu", "correctPlace", CORRECTION, FIRST_CARD, watchedTarget(firstCard),
        answers = mapOf(CORRECTION to """{"watched":true}"""), onTv = Retries.OnItsOwn, menu = { openTitleMenu(FIRST_CARD) }, menuSpot = MARK_WATCHED_LABEL,
        asTheServerHasIt = { state.home!!.rows.none { row -> row.cards.any { it.isFinished() } } },
        open = { list(Screen.Home) }) { openTitleMenu(FIRST_CARD); tap(MARK_WATCHED_LABEL) },
    historyWrite("Watched from History", """{"watched":true,"position":6000.0,"duration":6000.0}""") { openHistoryMenu(); tap(MARK_WATCHED_LABEL) },
    historyWrite("A place set in History", """{"resume_active":true,"position":1200.0,"duration":6000.0}""") {
        openHistoryMenu()
        tap("Resume at…")
        type("1200")
        tap("Save position")
    },
    playerWrite("An audio language in the player", "rememberAudioLanguage", "Spanish", preferenceTarget(AUDIO_LANGUAGE_TARGET)) { tap("Spanish") },
    playerWrite("A subtitle setting in the player", "savePlaybackPreferences", "Large", preferenceTarget(PLAYER_SETTINGS_TARGET),
        onTv = Retries.OnItsOwn, open = { if (surface.television) { tap("Size"); until("the sizes") { control("Large") != null } } }) { tap("Large") },
)

private fun leavingContinueWatching(name: String, open: RetryApp.() -> Unit) = RefusedWrite(name, "removeFromContinueWatching", VISIBILITY, FIRST_CARD, continueTarget(firstCard),
    answers = mapOf(VISIBILITY to hiddenFromContinue), onTv = Retries.OnItsOwn, menu = { openTitleMenu(FIRST_CARD) }, leaves = true,
    asTheServerHasIt = { control(FIRST_CARD) != null }, open = open) { leaveList(REMOVE_CONTINUE_LABEL) }

private fun historyWrite(name: String, saved: String, press: RetryApp.() -> Unit) = RefusedWrite(name, "correctPlace", CORRECTION, FIRST_CARD, watchedTarget(firstCard),
    answers = mapOf(CORRECTION to saved), asTheServerHasIt = { state.history.all { it.position == 600.0 && !it.watched } },
    open = { list(Screen.History) }, press = press)

private fun playerWrite(name: String, by: String, spot: String, target: MutationTarget, onTv: Retries = Retries.ByHand, open: RetryApp.() -> Unit = {}, press: RetryApp.() -> Unit) =
    RefusedWrite(name, by, "PUT $PREFERENCES", spot, target, answers = mapOf("PUT $PREFERENCES" to PLAYER_PREFERENCES), onTv = onTv, player = true,
        open = { openTracks(); open() }, press = press)

internal fun RetryApp.openTracks() {
    tap(if (surface.pointer) "Audio and subtitles" else "Audio & subtitles")
    until("the tracks") { control("Spanish") != null }
    frames(30)
}

private fun RetryApp.openHomeWithContinueWatching() {
    server.continueRow = true
    controller.refresh()
    until("Continue Watching") { !state.busy && shows("Continue Watching") }
    frames(30)
    if (surface.television) key(Key.DirectionUp)
    list(Screen.Home)
}

private fun RetryApp.leaveList(label: String) {
    openTitleMenu(FIRST_CARD)
    tap(label)
    until("the question") { control("Remove") != null }
    tap("Remove")
}

internal fun RetryApp.removeFirstCard(label: String) {
    server.gone = setOf(firstCard.identity.id)
    leaveList(label)
    until("Undo") { control(NOTICE_UNDO_LABEL) != null }
    clock.settle()
    frames(30)
}

private fun RetryApp.openChannelMenu() {
    until(FIRST_CHANNEL) { focused().singleOrNull().orEmpty().contains(FIRST_CHANNEL) }
    hold("Favourite channel")
}

private fun RetryApp.pickAvatar() {
    fun tiles() = windowsOf(this).first().filter { it.usable() && it.config.contains(SemanticsProperties.Selected) && it.config.contains(SemanticsProperties.ContentDescription) }
    until("the avatars") { tiles().size > 1 }
    frames(20)
    val tile = tiles().last { !it.config[SemanticsProperties.Selected] }
    if (surface.television) { focus(tile); key(Key.Enter) } else tile.config[SemanticsActions.OnClick].action!!.invoke()
    frames(4)
}
