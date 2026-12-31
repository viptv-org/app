package org.viptv.app.state

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.viptv.app.connection.*

@Immutable
data class LiveOrganizeState(
    val settings: LiveViewSettings = LiveViewSettings(),
    val categories: List<LiveCategoryRuleItem> = emptyList(),
    val presets: List<LiveLineupPreset> = emptyList(),
    val customCategories: List<LiveCustomCategory> = emptyList(),
    val preview: LiveLineupPreview? = null,
    val healthStatus: LiveHealthStatus? = null,
    val healthRead: PartRead = PartRead.Reading,
    val epgHealResult: LiveEpgHealResult? = null,
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
    val review: LineupReview? = null,
    val reviewSupported: Boolean = false,
) {
    internal val unreadHealth: PartRead? get() = healthRead.takeIf { healthStatus == null }
    internal val refreshedHealth: PartRead? get() = healthRead.takeIf { healthStatus != null }
}

private fun ApplicationController.liveOrganizeRemote(): RemoteConnection =
    connection ?: throw LocalFailure("Live TV organizer needs a server account.")

private fun ApplicationController.runLiveOrganize(
    clearNotice: Boolean = true,
    form: MutationTarget? = null,
    block: suspend (RemoteConnection) -> Unit,
) {
    if (mutable.value.liveOrganize.review?.saving != null) return
    val remote = try { liveOrganizeRemote() } catch (error: Exception) {
        updateState { it.copy(liveOrganize = it.liveOrganize.copy(busy = false, error = failureMessage(error))) }
        return
    }
    updateState { next ->
        next.copy(
            liveOrganize = next.liveOrganize.copy(
                busy = true,
                error = null,
                notice = if (clearNotice) null else next.liveOrganize.notice,
            ),
            mutations = if (form == null) next.mutations else next.mutations.starting(form),
        )
    }
    scope.launch {
        try {
            block(remote)
            if (connection === remote) {
                updateState { next ->
                    next.copy(liveOrganize = next.liveOrganize.copy(busy = false),
                        mutations = if (form == null) next.mutations else next.mutations.settled(form))
                }
            }
        } catch (cancelled: CancellationException) {
            if (form != null) updateState { it.copy(mutations = it.mutations.settled(form)) }
            throw cancelled
        } catch (error: Exception) {
            if (connection === remote) {
                if (error is RemoteFailure && error.sessionExpired && local == null) {
                    releasePlaybackSession()
                    resetLiveRequests()
                    discardStremioImport()
                    connection?.close(); connection = null
                    mutable.value = ApplicationState(error = "Session expired. Sign in again.")
                } else {
                    val message = failureMessage(error) ?: "Could not update Live TV organizer."
                    updateState { next ->
                        next.copy(
                            liveOrganize = next.liveOrganize.copy(busy = false, error = message.takeIf { form == null }),
                            mutations = if (form == null) next.mutations else next.mutations.failed(form, WriteFailure(message, failureKind(error))),
                        )
                    }
                }
            }
        }
    }
}

private suspend fun ApplicationController.refreshLiveAfterOrganize(clearConnection: Boolean = false) {
    val state = mutable.value
    if (state.selectedProfile == null || state.screen != Screen.Live) return
    val nextQuery = state.liveQuery.copy(
        connection_id = if (clearConnection) null else state.liveQuery.connection_id,
        group_id = null,
        offset = 0,
    )
    try {
        loadLive(nextQuery)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Keep the completed organizer write state if the background directory refresh fails transiently.
    }
}

fun ApplicationController.loadLiveOrganize() {
    pollLiveHealth()
    val profile = mutable.value.selectedProfile
    val epoch = connection?.accountAccessEpoch
    runLiveOrganize { remote ->
        val settingsBeforeLoad = mutable.value.liveOrganize.settings
        val (settings, categories, lineups) = coroutineScope {
            val settingsJob = async { remote.liveViewSettings() }
            val categoriesJob = async { remote.liveCategoryRules() }
            val lineupsJob = async { remote.liveLineups() }
            LiveOrganizeSnapshot(settingsJob.await(), categoriesJob.await(), lineupsJob.await())
        }
        if (connection === remote && remote.accountAccessEpoch == epoch && mutable.value.selectedProfile == profile) {
            updateState { next ->
                val saved = if (next.liveOrganize.settings === settingsBeforeLoad) settings else next.liveOrganize.settings
                next.copy(
                    liveOrganize = next.liveOrganize.copy(
                        settings = saved,
                        review = next.lineupReviewOffer(remote, saved, lineups.gapReview == true),
                        reviewSupported = lineups.gapReview != null,
                        categories = categories,
                        presets = lineups.presets,
                        customCategories = lineups.customCategories,
                        loaded = true,
                        error = null,
                    ),
                )
            }
        }
    }
}

private data class LiveOrganizeSnapshot(
    val settings: LiveViewSettings,
    val categories: List<LiveCategoryRuleItem>,
    val lineups: LiveLineupsCatalog,
)

fun ApplicationController.updateLiveViewSettings(settings: LiveViewSettings) {
    val base = mutable.value.liveOrganize.settings
    runLiveOrganize { remote -> saveLiveViewSettings(remote, settings, base) }
}

private suspend fun ApplicationController.saveLiveViewSettings(
    remote: RemoteConnection,
    settings: LiveViewSettings,
    base: LiveViewSettings,
) {
    val saved = remote.updateLiveViewSettings(settings, base)
    if (connection === remote) {
        val label = when (saved.mode) {
            "lineup" -> "Switched to Rebuilt lineup."
            "combined" -> "Switched to Combined sources."
            else -> "Live TV view settings saved."
        }
        updateState { next ->
            next.copy(liveOrganize = next.liveOrganize.copy(settings = saved, notice = label, error = null))
        }
        if (saved.mode != base.mode || saved.activeLineupId != base.activeLineupId) recheckLineupReview(remote)
        val clearConnection = saved.mode == "combined" || saved.mode == "lineup" || saved.combineSources
        refreshLiveAfterOrganize(clearConnection = clearConnection)
    }
}

fun ApplicationController.updateLiveViewSettings(
    mode: String = mutable.value.liveOrganize.settings.mode,
    activeLineupId: String? = mutable.value.liveOrganize.settings.activeLineupId,
    combineSources: Boolean = mutable.value.liveOrganize.settings.combineSources,
    autoEpgHeal: Boolean = mutable.value.liveOrganize.settings.autoEpgHeal,
) = updateLiveViewSettings(
    LiveViewSettings(
        mode = mode,
        activeLineupId = activeLineupId,
        combineSources = combineSources,
        autoEpgHeal = autoEpgHeal,
    ),
)

fun ApplicationController.toggleLiveCategoryHidden(sourceId: String, categoryId: String, hidden: Boolean) {
    val existing = mutable.value.liveOrganize.categories.find { it.sourceId == sourceId && it.categoryId == categoryId }
    val rule = LiveCategoryRuleUpdate(
        sourceId = sourceId,
        categoryId = categoryId,
        hidden = hidden,
        customName = existing?.customName,
        sortOrder = existing?.sortOrder,
    )
    runLiveOrganize { remote ->
        val updatedItems = remote.updateLiveCategoryRules(listOf(rule))
        if (connection === remote) {
            updateState { next ->
                val categories = updatedItems ?: next.liveOrganize.categories.map { item ->
                    if (item.sourceId == sourceId && item.categoryId == categoryId) item.copy(hidden = hidden) else item
                }
                next.copy(
                    liveOrganize = next.liveOrganize.copy(
                        categories = categories,
                        notice = if (hidden) "Category hidden." else "Category shown.",
                        error = null,
                    ),
                )
            }
            refreshLiveAfterOrganize()
        }
    }
}

fun ApplicationController.bulkSetLiveCategoriesHidden(targets: List<LiveCategoryRuleItem>, hidden: Boolean) {
    if (targets.isEmpty()) return
    val rules = targets.map { item ->
        LiveCategoryRuleUpdate(
            sourceId = item.sourceId,
            categoryId = item.categoryId,
            hidden = hidden,
            customName = item.customName,
            sortOrder = item.sortOrder,
        )
    }
    val keys = targets.mapTo(mutableSetOf()) { it.key }
    runLiveOrganize { remote ->
        val updatedItems = remote.updateLiveCategoryRules(rules)
        if (connection === remote) {
            val noun = if (targets.size == 1) "category" else "categories"
            updateState { next ->
                val categories = updatedItems ?: next.liveOrganize.categories.map { item ->
                    if (item.key in keys) item.copy(hidden = hidden) else item
                }
                next.copy(
                    liveOrganize = next.liveOrganize.copy(
                        categories = categories,
                        notice = "${targets.size} $noun ${if (hidden) "hidden" else "shown"}.",
                        error = null,
                    ),
                )
            }
            refreshLiveAfterOrganize()
        }
    }
}

internal fun liveCategoryRenameTarget(sourceId: String, categoryId: String) =
    MutationTarget(MutationKind.LiveOrganize, "rename:$sourceId:$categoryId")

internal val liveCategoryCreateTarget = MutationTarget(MutationKind.LiveOrganize, "create")

fun ApplicationController.renameLiveCategory(sourceId: String, categoryId: String, customName: String?, onSaved: () -> Unit = {}) {
    val existing = mutable.value.liveOrganize.categories.find { it.sourceId == sourceId && it.categoryId == categoryId }
    val normalized = customName?.trim()?.takeIf { it.isNotEmpty() }
    val rule = LiveCategoryRuleUpdate(
        sourceId = sourceId,
        categoryId = categoryId,
        hidden = existing?.hidden ?: false,
        customName = normalized,
        sortOrder = existing?.sortOrder,
    )
    runLiveOrganize(form = liveCategoryRenameTarget(sourceId, categoryId)) { remote ->
        val updatedItems = remote.updateLiveCategoryRules(listOf(rule))
        if (connection === remote) {
            updateState { next ->
                val categories = updatedItems ?: next.liveOrganize.categories.map { item ->
                    if (item.sourceId == sourceId && item.categoryId == categoryId) item.copy(customName = normalized) else item
                }
                next.copy(
                    liveOrganize = next.liveOrganize.copy(
                        categories = categories,
                        notice = if (normalized != null) "Category renamed." else "Category name reset.",
                        error = null,
                    ),
                )
            }
            onSaved()
            refreshLiveAfterOrganize()
        }
    }
}

fun ApplicationController.previewLiveLineup(
    lineupId: String,
    sensitivity: String = "balanced",
    preserveExisting: Boolean = false,
    sourceIds: List<String>? = null,
) = runLiveOrganize { remote ->
    val preview = remote.previewLiveLineup(lineupId, sensitivity, preserveExisting, sourceIds)
    if (connection === remote) {
        updateState { next ->
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    preview = preview,
                    notice = "Preview ready: ${preview.matchedChannels} / ${preview.totalLineupChannels} channels matched.",
                    error = null,
                ),
            )
        }
    }
}

fun ApplicationController.applyLiveLineup(
    lineupId: String,
    sensitivity: String = "balanced",
    preserveExisting: Boolean = false,
    sourceIds: List<String>? = null,
) = runLiveOrganize { remote ->
    val applied = remote.applyLiveLineup(lineupId, sensitivity, preserveExisting, sourceIds)
    if (connection === remote) {
        updateState { next ->
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    settings = next.liveOrganize.settings.copy(mode = "lineup", activeLineupId = lineupId),
                    review = null,
                    preview = applied,
                    notice = "Lineup rebuilt: ${applied.matchedChannels} / ${applied.totalLineupChannels} channels active.",
                    error = null,
                ),
            )
        }
        recheckLineupReview(remote)
        refreshLiveAfterOrganize(clearConnection = true)
    }
}

fun ApplicationController.createLiveCustomCategory(
    name: String,
    sortOrder: Int = mutable.value.liveOrganize.customCategories.size,
    onSaved: () -> Unit = {},
) {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) {
        updateState { it.copy(liveOrganize = it.liveOrganize.copy(error = "Enter a category name.")) }
        return
    }
    runLiveOrganize(form = liveCategoryCreateTarget) { remote ->
        val created = remote.createLiveCustomCategory(trimmed, sortOrder)
        if (connection === remote) {
            updateState { next ->
                val list = (next.liveOrganize.customCategories.filterNot { it.id == created.id } + created)
                    .sortedWith(compareBy<LiveCustomCategory> { it.sortOrder }.thenBy { it.id })
                next.copy(
                    liveOrganize = next.liveOrganize.copy(
                        customCategories = list,
                        notice = "Custom category created.",
                        error = null,
                    ),
                )
            }
            onSaved()
            refreshLiveAfterOrganize()
        }
    }
}

fun ApplicationController.deleteLiveCustomCategory(id: Long) = runLiveOrganize { remote ->
    remote.deleteLiveCustomCategory(id)
    if (connection === remote) {
        updateState { next ->
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    customCategories = next.liveOrganize.customCategories.filterNot { it.id == id },
                    notice = "Custom category removed.",
                    error = null,
                ),
            )
        }
        refreshLiveAfterOrganize()
    }
}

fun ApplicationController.startLiveHealthCheck(
    sourceIds: List<String>? = null,
    categoryIds: List<String>? = null,
    limit: Int? = null,
    scope: String? = null,
) = runLiveOrganize { remote ->
    val status = remote.startLiveHealthCheck(sourceIds, categoryIds, limit, scope)
    if (connection === remote) {
        updateState { next ->
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    healthStatus = status,
                    notice = if (status.running) "Stream health check running on your server — safe to leave this page." else "Stream health check complete.",
                    error = null,
                ),
            )
        }
        if (status.completed) refreshLiveAfterOrganize()
    }
}

fun ApplicationController.cancelLiveHealthCheck() = runLiveOrganize { remote ->
    val status = remote.cancelLiveHealthCheck()
    if (connection === remote) {
        updateState { next ->
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    healthStatus = status,
                    notice = "Stream health check stopped.",
                    error = null,
                ),
            )
        }
    }
}

fun ApplicationController.askForLiveHealth() {
    if (connection == null) return
    updateState { it.copy(liveOrganize = it.liveOrganize.copy(healthRead = PartRead.ReadingAgain)) }
    pollLiveHealth()
}

fun ApplicationController.pollLiveHealth() = askOnce("Live health") {
    val remote = connection ?: return@askOnce null
    val profile = mutable.value.selectedProfile
    val known = mutable.value.liveOrganize.healthStatus
    if (known == null) updateState { it.copy(liveOrganize = it.liveOrganize.copy(healthRead = it.liveOrganize.healthRead.askedAgain())) }
    scope.launch {
        val read = try { readOr(null) { remote.liveHealthStatus() } }
            catch (_: RemoteFailure) { return@launch expireSession(remote, null) }
        if (connection !== remote || mutable.value.selectedProfile != profile) return@launch
        if (mutable.value.liveOrganize.healthStatus.let { it != null && it !== known }) return@launch updateState {
            it.copy(liveOrganize = it.liveOrganize.copy(healthRead = PartRead.Reading))
        }
        val finished = known?.running == true && read?.completed == true
        updateState { next ->
            val quiet = read == null && known != null && next.liveOrganize.healthRead != PartRead.ReadingAgain
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    healthStatus = read ?: known,
                    healthRead = if (quiet) next.liveOrganize.healthRead else partRead(read),
                    notice = if (finished) "Stream health check complete." else next.liveOrganize.notice,
                ),
            )
        }
        if (finished) scope.launch { refreshLiveAfterOrganize() }
    }
}

fun ApplicationController.runLiveEpgHeal(apply: Boolean) = runLiveOrganize { remote ->
    val result = remote.runLiveEpgHeal(apply)
    if (connection === remote) {
        val message = if (apply) {
            "Healed ${result.healed} missing channel guides."
        } else {
            "Preview: ${result.healed} of ${result.missingBefore} missing guides can be healed."
        }
        updateState { next ->
            next.copy(
                liveOrganize = next.liveOrganize.copy(
                    epgHealResult = result,
                    notice = message,
                    error = null,
                ),
            )
        }
        if (apply && result.healed > 0L) refreshLiveAfterOrganize()
    }
}

fun ApplicationController.pinLiveEpg(channelId: String, epgId: String?) {
    val channel = channelId.trim()
    if (channel.isEmpty()) {
        updateState { it.copy(liveOrganize = it.liveOrganize.copy(error = "Enter a channel ID.")) }
        return
    }
    val guide = epgId?.trim()?.takeIf { it.isNotEmpty() }
    runLiveOrganize { remote ->
        remote.pinLiveEpg(channel, guide)
        if (connection === remote) {
            updateState { next ->
                next.copy(
                    liveOrganize = next.liveOrganize.copy(
                        notice = if (guide != null) "EPG guide pinned." else "EPG pin cleared.",
                        error = null,
                    ),
                )
            }
            refreshLiveAfterOrganize()
        }
    }
}
