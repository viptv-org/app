package org.viptv.app.state

import kotlinx.coroutines.CancellationException
import org.viptv.app.components.ServerMessages
import org.viptv.app.connection.*

fun ApplicationController.openParentTitles(profile: String) {
    if (mutable.value.busy) return
    run {
        val selected = mutable.value.parentSettings?.profiles?.singleOrNull { it.id == profile }
            ?: throw LocalFailure("Refresh parental controls and choose a profile.")
        updateState { next -> next.copy(parentTitles = ParentTitlesState(profile, selected.name)) }
        parentTitlesRequest { remote, state ->
            val page = remote.approvedTitles(state.profile)
            val blocked = remote.blockedTitles(state.profile)
            state.copy(approved = page, loaded = true, nextOffset = if (page.size == 500) 500 else null,
                blocked = blocked, blockedLoaded = true,
                blockedNextOffset = if (blocked.size == 500) 500 else null)
        }
    }
}

fun ApplicationController.closeParentTitles() {
    job?.cancel(); generation++
    updateState { next -> next.copy(parentTitles = null, busy = false, error = null) }
}

fun ApplicationController.searchParentTitles(query: String) {
    if (mutable.value.busy) return
    run {
        val term = query.trim().take(200)
        if (term.isEmpty()) throw LocalFailure("Enter a title to search.")
        updateState { next -> next.copy(parentTitles = next.parentTitles?.copy(query = term, rows = emptyList(), searched = false, notice = null)) }
        parentTitlesRequest { remote, state -> state.copy(rows = remote.parentTitleSearch(state.profile, term).rows, searched = true) }
    }
}

fun ApplicationController.refreshApprovedTitles(more: Boolean = false) {
    if (mutable.value.busy) return
    run {
        parentTitlesRequest { remote, state ->
            val offset = if (more) state.nextOffset ?: return@parentTitlesRequest state else 0
            val page = remote.approvedTitles(state.profile, offset)
            state.copy(approved = (if (more) state.approved + page else page).distinctBy(::approvedTitleKey),
                loaded = true, nextOffset = if (page.size == 500) offset + page.size else null, notice = null)
        }
    }
}

fun ApplicationController.refreshBlockedTitles(more: Boolean = false) {
    if (mutable.value.busy) return
    run {
        parentTitlesRequest { remote, state ->
            val offset = if (more) state.blockedNextOffset ?: return@parentTitlesRequest state else 0
            val page = remote.blockedTitles(state.profile, offset)
            state.copy(blocked = (if (more) state.blocked + page else page).distinctBy { it.type to it.id },
                blockedLoaded = true, blockedNextOffset = if (page.size == 500) offset + page.size else null, notice = null)
        }
    }
}

fun ApplicationController.blockParentTitle(selected: org.viptv.engine.wire.Card) {
    if (mutable.value.busy) return
    run {
        parentTitlesRequest { remote, state ->
            val kind = selected.identity.kind
            if (kind != "movie" && kind != "series") throw LocalFailure("Only movies and series can be blocked.")
            if (mutable.value.selectedProfile == state.profile) invalidatePolicyContent()
            val blocked = remote.saveBlockedTitle(state.profile, kind, selected.identity.id, true, selected.title, selected.poster)
            val page = remote.blockedTitles(state.profile)
            remote.refreshedSearchRows(state.copy(blocked = page, blockedLoaded = true, blockedNextOffset = if (page.size == 500) 500 else null,
                notice = if (blocked) "${selected.title} is blocked for ${state.profileName}."
                else "${selected.title} is still hidden for ${state.profileName}."))
        }
    }
}

fun ApplicationController.unblockParentTitle(selected: BlockedTitle) {
    if (mutable.value.busy) return
    run {
        parentTitlesRequest { remote, state ->
            val stored = state.blocked.singleOrNull { it.type == selected.type && it.id == selected.id }
                ?: throw LocalFailure("Refresh the blocked titles first.")
            if (mutable.value.selectedProfile == state.profile) invalidatePolicyContent()
            val stillBlocked = remote.saveBlockedTitle(state.profile, stored.type, stored.id, false)
            val page = remote.blockedTitles(state.profile)
            val title = stored.name ?: stored.id
            remote.refreshedSearchRows(state.copy(blocked = page, blockedLoaded = true, blockedNextOffset = if (page.size == 500) 500 else null,
                notice = if (stillBlocked) "$title is still hidden by another block for ${state.profileName}."
                else "$title is no longer blocked for ${state.profileName}."))
        }
    }
}

fun ApplicationController.approveParentTitle(rowId: String, selected: org.viptv.engine.wire.Card) {
    if (mutable.value.busy) return
    run {
        parentTitlesRequest { remote, state ->
            val row = state.rows.singleOrNull { it.id == rowId } ?: throw LocalFailure("Search for the title again.")
            val item = row.items.singleOrNull { cardLookupKey(it.card) == cardLookupKey(selected) }
                ?: throw LocalFailure("Search for the title again.")
            if (!item.approval_supported) throw LocalFailure(ServerMessages.human(item.message, ServerMessages.PARENT_TITLE))
            val saved = remote.saveTitleApproval(state.profile, item.card.identity.kind, item.card.identity.id, true, row.provider_id, row.addon_id, item.card)
            val page = remote.approvedTitles(state.profile)
            state.copy(approved = (page + listOfNotNull(saved)).distinctBy(::approvedTitleKey), loaded = true,
                nextOffset = if (page.size == 500) 500 else null,
                notice = "Title approved for ${state.profileName}.")
        }
    }
}

fun ApplicationController.revokeParentTitle(selected: ApprovedTitle) {
    if (mutable.value.busy) return
    run {
        parentTitlesRequest { remote, state ->
            val stored = state.approved.singleOrNull { approvedTitleKey(it) == approvedTitleKey(selected) }
                ?: throw LocalFailure("Refresh the approved titles first.")
            if (stored.metadata_origin != null && stored.card == null)
                throw LocalFailure("Refresh this approval before removing it.")
            if (mutable.value.selectedProfile == state.profile) invalidatePolicyContent()
            remote.saveTitleApproval(state.profile, stored.card?.identity?.kind ?: stored.type, stored.card?.identity?.id ?: stored.id, false, expected = stored.card)
            val page = remote.approvedTitles(state.profile)
            state.copy(approved = page, loaded = true, nextOffset = if (page.size == 500) 500 else null,
                notice = "Approval removed. The profile’s age restrictions apply again.")
        }
    }
}

private suspend fun RemoteConnection.refreshedSearchRows(state: ParentTitlesState): ParentTitlesState =
    if (state.query.isNotBlank() && (state.searched || state.rows.isNotEmpty()))
        state.copy(rows = parentTitleSearch(state.profile, state.query).rows, searched = true)
    else state

private suspend fun ApplicationController.parentTitlesRequest(action: suspend (RemoteConnection, ParentTitlesState) -> ParentTitlesState) {
    val remote = connection ?: throw LocalFailure("Connect to your account first.")
    val state = mutable.value.parentTitles ?: throw LocalFailure("Choose a profile first.")
    val owner = generation
    try {
        val result = action(remote, state)
        if (connection === remote && generation == owner && mutable.value.parentTitles?.profile == state.profile)
            updateState { next -> next.copy(parentTitles = result) }
    } catch (failure: RemoteFailure) {
        if (failure.status == 403) {
            val settings = try { remote.profileManagement() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (connection === remote && generation == owner)
                updateState { next -> next.copy(parentTitles = null, parentSettings = settings) }
            throw LocalFailure("Unlock parental controls and try again.")
        }
        if (failure.status == 404) throw LocalFailure("This server does not support approved and blocked titles. Update the server and try again.")
        if (failure.status == 409) throw LocalFailure("The profile or its integrations changed. Refresh and try again.")
        if (failure.status == 422) throw LocalFailure("This title cannot be approved through the selected integration.")
        throw failure
    }
}
