package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.viptv.app.connection.*
import org.viptv.engine.wire.Card

private const val NAVIGATION_SAVE_DELAY = 300L

private val rememberedScreens = setOf(Screen.Home, Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime,
    Screen.Search, Screen.Library, Screen.Details)

private val updateReopenScreens = rememberedScreens + setOf(Screen.Settings, Screen.Calendar, Screen.Live, Screen.History,
    Screen.ContinueWatching, Screen.Downloads)

@Serializable
internal data class ReopenRoute(val profile: String, val navigation: SavedNavigation)

// A launch with downloads that has not connected yet opens on Downloads.
private val reopenLandings = setOf(Screen.Home, Screen.Downloads)

private val reopenCodec = Json { ignoreUnknownKeys = true }

internal fun ApplicationState.navigationRecord(): SavedNavigation? {
    if (selectedProfile == null || screen !in rememberedScreens) return null
    val browse = browseQuery.firstPage()
    val library = libraryQuery.copy(offset = 0)
    return when (screen) {
        Screen.Details -> detail?.item?.let {
            SavedNavigation(screen.name, browse, searchTerm, library, it, detailReturnScreen.name)
        }
        else -> SavedNavigation(screen.name, browse, searchTerm, library)
    }
}

internal fun ApplicationController.rememberNavigation(browse: BrowseQuery? = null) {
    val state = mutable.value
    val profile = state.selectedProfile ?: return
    val snapshot = state.navigationRecord() ?: return
    val record = browse?.let { snapshot.copy(browse = it.firstPage()) } ?: snapshot
    if (record == rememberedNavigation && profile == rememberedNavigationProfile) return
    rememberedNavigation = record
    rememberedNavigationProfile = profile
    navigationSaveJob?.cancel()
    navigationSaveJob = scope.launch {
        delay(NAVIGATION_SAVE_DELAY)
        try { sessionStore.saveNavigation(profile, record) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { }
    }
}

internal fun ApplicationState.updateReopenRecord(pickedSeason: Pair<String, Long>?): SavedNavigation? {
    if (selectedProfile == null) return null
    return when (screen) {
        Screen.Player, Screen.Sources -> playedTitleRecord()
        Screen.Settings -> SavedNavigation(Screen.Settings.name, settings = settingsPage?.section ?: settingsEntrySection)
        Screen.Details -> navigationRecord()?.let { record ->
            val key = detail?.item?.let(::cardLookupKey)
            record.copy(season = pickedSeason?.takeIf { it.first == key }?.second)
        }
        in updateReopenScreens -> navigationRecord() ?: SavedNavigation(screen.name)
        else -> null
    }
}

internal fun ApplicationState.playedTitleRecord(): SavedNavigation? {
    if (playback?.live == true) return SavedNavigation(Screen.Live.name)
    val played = sourceTitle
    val shown = detail?.item?.takeUnless { detailShell }
    val title = when {
        shown != null && (played == null || played.belongsTo(shown)) -> shown
        played == null -> return null
        played.identity.episode != null -> played.parent_identity?.let {
            Card(it, provider_id = played.provider_id, title = "", badges = emptyList(), metadata_origin = played.metadata_origin)
        }
        else -> played
    } ?: return null
    return SavedNavigation(Screen.Details.name, browseQuery.firstPage(), searchTerm, libraryQuery.copy(offset = 0), title,
        detailReturnScreen.name, season = played?.identity?.episode?.season)
}

private fun Card.belongsTo(title: Card): Boolean {
    if (cardLookupKey(this) == cardLookupKey(title)) return true
    val parent = parent_identity ?: return false
    return parent.kind == title.identity.kind && parent.id == title.identity.id
}

fun ApplicationController.reopenRoute(): String? {
    val state = mutable.value
    val profile = state.selectedProfile ?: return null
    val record = state.updateReopenRecord(pickedDetailSeason) ?: return null
    return reopenCodec.encodeToString(ReopenRoute.serializer(), ReopenRoute(profile, record))
}

fun ApplicationController.reopenAfterUpdate(route: String) {
    pendingReopen = try { reopenCodec.decodeFromString(ReopenRoute.serializer(), route) } catch (_: Exception) { null }
}

fun ApplicationController.detailSeasonPicked(title: Card, season: Long?) {
    pickedDetailSeason = season?.let { cardLookupKey(title) to it }
}

internal fun ApplicationController.resumeReopen(): Boolean {
    val reopen = pendingReopen ?: return false
    val state = mutable.value
    val profile = state.selectedProfile ?: return false
    pendingReopen = null
    if (reopen.profile != profile || state.screen !in reopenLandings || state.navBack.isNotEmpty()) return false
    applyNavigationRecord(reopen.navigation, profile)
    return true
}

fun ApplicationController.openWebLocation(location: WebLocation) {
    pendingWebLocation = location
    resumeWebLocation()
}

private fun ApplicationController.resumeWebLocation(): Boolean {
    val location = pendingWebLocation ?: return false
    val state = mutable.value
    val profile = state.selectedProfile ?: return false
    if (state.screen !in reopenLandings) return false
    pendingWebLocation = null
    if (state.navBack.isEmpty()) applyNavigationRecord(location.savedNavigation(), profile)
    return true
}

internal fun ApplicationController.resumeNavigation() {
    if (resumeHomeScreenTitle()) { pendingReopen = null; pendingWebLocation = null; return }
    if (resumeReopen()) { pendingWebLocation = null; return }
    if (resumeWebLocation()) return
    if (mutable.value.selectedProfile == null || mutable.value.screen != Screen.Home) return
    navigationRestoreJob = scope.launch {
        val profile = mutable.value.selectedProfile ?: return@launch
        val record = try { sessionStore.navigation(profile) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null } ?: return@launch
        applyNavigationRecord(record, profile)
    }
}

private fun ApplicationController.applyNavigationRecord(saved: SavedNavigation, profile: String) {
    val target = updateReopenScreens.firstOrNull { it.name == saved.screen } ?: return
    if (target == Screen.Home) return
    if (mutable.value.selectedProfile != profile || mutable.value.screen !in reopenLandings) return
    saved.browse?.let { updateState { next -> next.copy(browseQuery = it.firstPage()) } }
    if (saved.search.isNotBlank()) updateState { next -> next.copy(searchTerm = saved.search) }
    saved.library?.let { updateState { next -> next.copy(libraryQuery = it.copy(offset = 0)) } }
    when (target) {
        Screen.Discover, Screen.Movies, Screen.Series, Screen.Anime -> navigate(target, record = false, browse = saved.browse)
        Screen.Search -> {
            navigate(Screen.Search, record = false)
            if (saved.search.isNotBlank()) search(saved.search)
        }
        Screen.Library -> navigate(Screen.Library, record = false)
        Screen.Details -> saved.detail?.let { restoreDetails(it, screenNamed(saved.detailReturn), saved.season) }
        Screen.Settings -> {
            updateState { next -> next.copy(settingsEntrySection = saved.settings, settingsPage = null) }
            navigate(Screen.Settings, record = false)
        }
        else -> navigate(target, record = false)
    }
}

private fun screenNamed(name: String?): Screen = Screen.entries.firstOrNull { it.name == name } ?: Screen.Home

private fun ApplicationController.restoreDetails(card: Card, returnScreen: Screen, season: Long?) {
    val profile = mutable.value.selectedProfile ?: return
    beginDetails()
    updateState { next -> next.copy(detailReturnScreen = returnScreen, navBack = emptyList()) }
    val navigation = navigationGeneration
    val remote = connection
    val device = local
    scope.launch {
        val detail = try { device?.detail(profile, card) ?: requireNotNull(remote).detail(card) }
        catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (error is RemoteFailure && error.sessionExpired && device == null) { expireSession(remote, device); return@launch }
            null
        }
        if (navigationGeneration != navigation || mutable.value.screen != Screen.Details ||
            mutable.value.selectedProfile != profile || connection !== remote || local !== device) return@launch
        if (detail == null) {
            updateState { next -> next.copy(screen = Screen.Home, busy = false, error = null, detail = null,
                detailHistory = emptyList(), navBack = emptyList(), playTapTitle = null, detailFailure = null) }
            return@launch
        }
        updateState { next -> next.copy(detail = detail.withCardPresentation(card), detailFocus = season?.let { DetailFocus(it) }) }
    }
}
