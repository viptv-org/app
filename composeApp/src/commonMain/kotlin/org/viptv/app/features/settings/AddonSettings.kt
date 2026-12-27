package org.viptv.app.features.settings

import org.viptv.app.components.DangerConfirmButton
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.rememberFailureReveal
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.ListRowSkeleton
import org.viptv.app.components.FocusLazyColumn as LazyColumn
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.viptv.app.components.BackControl
import org.viptv.app.components.Button
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.LocalPointerHover
import org.viptv.app.components.LocalUnreadAccess
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.PhoneSheet
import org.viptv.app.components.rememberFormSave
import org.viptv.app.components.TextButton
import org.viptv.app.components.UnreadPartLine
import org.viptv.app.components.SkeletonCard
import org.viptv.app.connection.AddonInstallConsent
import org.viptv.app.connection.AddonInstallPreview
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.state.ADDON_INSTALL_TARGET
import org.viptv.app.state.ADDON_ORDER_TARGET
import org.viptv.app.state.ADDON_TRACKING_SCOPE_CHANGED
import org.viptv.app.state.addonTarget
import org.viptv.app.state.addonTrackingTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.IntegrationConnection

@Composable
internal fun AddonSettings(
    local: Boolean,
    addons: List<IntegrationConnection>,
    enabledAddonIds: Set<String>,
    busy: Boolean,
    error: String?,
    sessionNotice: String?,
    install: (String) -> Unit,
    toggle: (String, Boolean) -> Unit,
    remove: (String) -> Unit,
    back: (() -> Unit)?,
    managementAvailable: Boolean,
    installWithCompletion: ((String, (Boolean) -> Unit) -> Unit)?,
    logos: Map<String, String>,
    initialAddonId: String?,
    configurableAddons: Set<String>,
    configure: (String) -> Unit,
    configureFailure: Pair<String, String>?,
    retryConfigure: () -> Unit,
    profileChangesAvailable: Boolean,
    inventoryLoaded: Boolean,
    retryInventory: () -> Unit,
    reorder: ((List<String>) -> Unit)?,
    addonTracking: Map<String, AddonTrackingStatus>,
    previewAddon: (suspend (String) -> AddonInstallPreview?)?,
    installWithConsent: ((String, AddonInstallConsent?, (Boolean) -> Unit) -> Unit)?,
    setTrackingConsent: ((String, Boolean?, Boolean?) -> Unit)?,
    retryTrackingConsent: ((String) -> Unit)?,
    profileId: String?,
    useDetailsSheet: Boolean?,
) {
    val address = rememberTextFieldState()
    var installing by remember { mutableStateOf(false) }
    var submission by remember { mutableStateOf<Any?>(null) }
    var preview by remember { mutableStateOf<AddonInstallPreview?>(null) }
    var allowTracking by remember { mutableStateOf(false) }
    var overlapOptIn by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var detailsAddonId by remember { mutableStateOf<String?>(null) }
    var returnFocusAddonId by remember { mutableStateOf<String?>(null) }
    val rowRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val scope = rememberCoroutineScope()

    fun resetInstallPreview() {
        previewJob?.cancel()
        previewJob = null
        previewing = false
        preview = null
        allowTracking = false
        overlapOptIn = false
        previewError = null
    }

    DisposableEffect(Unit) {
        onDispose {
            submission = null
            previewJob?.cancel()
        }
    }

    // Profile switch clears any in-flight install consent or open details so another profile never inherits them.
    LaunchedEffect(profileId) {
        resetInstallPreview()
        detailsAddonId = null
    }

    val trimmedAddress = address.text.toString().trim()
    LaunchedEffect(trimmedAddress) {
        if (preview != null && preview?.address != trimmedAddress) {
            resetInstallPreview()
        } else if (previewError != null) {
            previewError = null
        }
    }

    val installForm = key(trimmedAddress, installing) { rememberFormSave(addonTarget(ADDON_INSTALL_TARGET)) }
    LaunchedEffect(installForm.failure) {
        if (installForm.failure == ADDON_TRACKING_SCOPE_CHANGED) resetInstallPreview()
    }

    LaunchedEffect(detailsAddonId) {
        val targetId = returnFocusAddonId
        if (detailsAddonId == null && targetId != null) {
            returnFocusAddonId = null
            withFrameNanos { }
            runCatching { rowRequesters[targetId]?.requestFocus() }
        }
    }

    val mutations = LocalPendingMutation.current
    val installingPending = installingAddon()
    val formBusy = busy || submission != null || installingPending || previewing
    val closeInstall = {
        if (!busy && submission == null && !previewing) {
            submission = null
            installing = false
            resetInstallPreview()
        }
    }

    fun dispatchInstall(url: String, consent: AddonInstallConsent?) {
        installForm.sent()
        val consentComplete = installWithConsent
        val legacyComplete = installWithCompletion
        if (consentComplete != null) {
            val owner = Any()
            submission = owner
            consentComplete(url, consent) { success ->
                if (submission === owner) {
                    submission = null
                    if (success) {
                        address.clearText()
                        resetInstallPreview()
                        installing = false
                    }
                }
            }
        } else if (legacyComplete != null) {
            val owner = Any()
            submission = owner
            legacyComplete(url) { success ->
                if (submission === owner) {
                    submission = null
                    if (success) {
                        address.clearText()
                        resetInstallPreview()
                        installing = false
                    }
                }
            }
        } else {
            install(url)
        }
    }

    val submitInstall: () -> Unit = submit@{
        if (busy || submission != null || previewing || trimmedAddress.isEmpty()) return@submit
        val activePreview = preview?.takeIf { it.address == trimmedAddress }
        if (activePreview != null && activePreview.tracking) {
            if (activePreview.kids || !activePreview.canInstall || !allowTracking) return@submit
            val consent = AddonInstallConsent(
                allowTracking = true,
                overlapOptIn = activePreview.overlap.linked && overlapOptIn,
                scopeFingerprint = activePreview.scopeFingerprint,
            )
            dispatchInstall(trimmedAddress, consent)
            return@submit
        }
        val checker = previewAddon
        if (checker == null) {
            dispatchInstall(trimmedAddress, null)
            return@submit
        }
        previewing = true
        previewError = null
        val requestedUrl = trimmedAddress
        previewJob?.cancel()
        previewJob = scope.launch {
            val result = try {
                checker(requestedUrl)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (address.text.toString().trim() == requestedUrl) {
                    previewing = false
                    previewError = error.message ?: "Could not check this add-on. Try again."
                }
                return@launch
            }
            if (address.text.toString().trim() != requestedUrl) return@launch
            previewing = false
            if (result != null && result.tracking) {
                preview = result
                allowTracking = false
                overlapOptIn = false
            } else {
                dispatchInstall(requestedUrl, null)
            }
        }
    }

    var removing by remember { mutableStateOf<IntegrationConnection?>(null) }
    var query by remember { mutableStateOf("") }
    var provides by remember { mutableStateOf<AddonProvides?>(null) }
    val filter = AddonFilter(query, provides)
    val counts = remember(addons) { addonProvidesCounts(addons) }
    val shown = filter.filtered(addons)
    val waiting = !inventoryLoaded && error == null && addons.isEmpty()
    val reorderable = reorder != null && managementAvailable && addons.size > 1
    var reorderMode by remember { mutableStateOf(false) }
    var moved by remember { mutableStateOf<String?>(null) }
    val reordering = reorderMode && reorderable
    val orderPending = mutations.isPending(ADDON_ORDER_TARGET)
    val movedRow = rememberFailureReveal(ADDON_ORDER_TARGET.takeIf { moved != null })
    var changed by remember { mutableStateOf<String?>(null) }
    val changedTarget = changed?.let(::addonTarget)
    val listState = rememberPageListState()
    LaunchedEffect(changedTarget?.let(mutations::failure)) {
        val row = shown.indexOfFirst { it.id == changed } + 1
        if (changedTarget?.let(mutations::failure) != null && row > 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == row }) listState.scrollToItem(row)
    }
    val changedRow = rememberFailureReveal(changedTarget)
    val configureFailureRow = remember { BringIntoViewRequester() }
    LaunchedEffect(configureFailure) {
        if (configureFailure != null) { withFrameNanos { }; configureFailureRow.bringIntoView() }
    }
    val targetRow = remember(shown, initialAddonId) { shown.indexOfFirst { it.id == initialAddonId } }
    val targetFocus = remember(initialAddonId) { FocusRequester() }
    LaunchedEffect(targetRow) { if (targetRow >= 0) listState.scrollToItem(targetRow + 1) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 640.dp
        val detailsSheet = useDetailsSheet ?: (compact || !LocalPointerHover.current)
        val pane = settingsPanePadding(compact)
        LazyColumn(
            Modifier.widthIn(max = 824.dp).fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(
                start = pane.calculateStartPadding(LocalLayoutDirection.current),
                top = if (compact) 0.dp else pane.calculateTopPadding(),
                end = pane.calculateEndPadding(LocalLayoutDirection.current),
                bottom = pane.calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // One item, so the row list starts at index 1 and a row's position is its own index plus one.
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    if (compact) Box(Modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
                        back?.let { BackControl(it, Modifier.align(Alignment.CenterStart)) }
                        Text("Add-ons", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        back?.let { BackControl(it, desktop = true) }
                        SettingsPaneTitle("Add-ons")
                    }
                    configureFailure?.let { (_, message) ->
                        Row(Modifier.bringIntoViewRequester(configureFailureRow), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(message, color = Palette.danger, modifier = Modifier.weight(1f, fill = false))
                            TextButton(retryConfigure) { Text("Try again") }
                        }
                    }
                    Text(
                        if (local) "Add-ons find the movies, series and channels you watch. Installed add-ons are shared by profiles on this device; switches apply to the current profile."
                        else "Add-ons find the movies, series and channels you watch. Installed add-ons belong to this account; switches apply to the current profile.",
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = Palette.secondary,
                    )
                    sessionNotice?.let { Text(it, color = Palette.danger) }
                    if (compact && managementAvailable) {
                        Button(
                            onClick = { resetInstallPreview(); installing = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Palette.text, contentColor = Palette.background),
                        ) {
                            Icon(Lucide.Plus, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Add an add-on", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (!compact && managementAvailable) AddonInstallForm(
                        address = address,
                        busy = busy || submission != null || installingPending,
                        install = submitInstall,
                        preview = preview?.takeIf { it.address == trimmedAddress },
                        allowTracking = allowTracking,
                        onAllowTrackingChange = { allowTracking = it },
                        overlapOptIn = overlapOptIn,
                        onOverlapOptInChange = { overlapOptIn = it },
                        previewing = previewing,
                        failure = previewError ?: installForm.failure,
                    )
                    if (busy && !waiting) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.accent)
                    val unread = LocalUnreadAccess.current.addons
                    unread?.let { UnreadPartLine(it) }
                    settingsGateMessage(managementAvailable, addonManagementUnavailable.takeIf { unread == null }, error)?.let { (text, failure) ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text, Modifier.weight(1f, fill = false), color = if (failure) Palette.danger else Palette.secondary)
                            if (failure) TextButton(retryInventory, enabled = !busy) { Text("Retry") }
                        }
                    }
                    if (waiting) AddonFilterSkeleton()
                    if (addons.isNotEmpty()) {
                        AddonFilterControls(query, { query = it }, provides, { provides = it }, counts, shown.size, addons.size)
                    }
                    if (addons.isNotEmpty() && (!compact || reorderable) || waiting && (!compact || managementAvailable)) Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!compact) Text("Installed", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        if (orderPending) MutationSpinner(16.dp, color = Palette.secondary)
                        if (reorderable || waiting && managementAvailable) TextButton({ reorderMode = !reordering }, enabled = !waiting) {
                            if (!reordering) { Icon(Lucide.ArrowUpDown, null, Modifier.size(16.dp), tint = Palette.text); Spacer(Modifier.width(6.dp)) }
                            Text(if (reordering) "Done" else "Reorder", color = Palette.text, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (reordering) Text(
                        if (shown.size < addons.size) "Filtered add-ons swap with the next one shown; hidden add-ons keep their place."
                        else "Add-ons higher in the list come first on Home, Discover and Search.",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = Palette.secondary,
                    )
                    if (shown.none { it.id == moved }) MutationFailure(ADDON_ORDER_TARGET, Modifier.fillMaxWidth())
                    if (inventoryLoaded && addons.isEmpty() && !busy && error == null) Text("No add-ons installed.", color = Palette.secondary)
                    if (addons.isNotEmpty() && shown.isEmpty()) Text("No add-ons match.", color = Palette.secondary)
                }
            }
            if (waiting) item(key = "loading") {
                ListRowSkeleton(rows = 3, artwork = 44.dp, artworkRatio = 1f, gap = 18.dp, artworkGap = 12.dp, artworkRadius = 12.dp,
                    card = SkeletonCard(14.dp, PaddingValues(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), alignment = Alignment.Top,
                        height = if (compact && managementAvailable) 124.dp else 72.dp))
            }
            items(shown, key = { it.id }) { addon ->
                val tracking = addonTracking[addon.id]?.takeIf { it.tracking }
                val rowRequester = remember(addon.id) { rowRequesters.getOrPut(addon.id) { FocusRequester() } }
                AddonSettingsRow(
                    addon = addon,
                    enabled = addon.id in enabledAddonIds,
                    busy = busy,
                    manageable = managementAvailable,
                    toggle = { changed = addon.id; toggle(addon.id, it) },
                    remove = { removing = addon },
                    logo = logos[addon.id],
                    highlighted = addon.id == initialAddonId,
                    focusRequester = targetFocus.takeIf { addon.id == initialAddonId },
                    configurable = addon.id in configurableAddons,
                    reconfigure = { configure(addon.id) },
                    profileChangesAvailable = profileChangesAvailable,
                    compact = compact,
                    reorder = if (reordering) AddonRowReorder(
                        up = addonOrderAfterMove(addons, shown, addon.id, -1)?.let { order -> { moved = addon.id; reorder?.invoke(order) } },
                        down = addonOrderAfterMove(addons, shown, addon.id, 1)?.let { order -> { moved = addon.id; reorder?.invoke(order) } },
                    ) else null,
                    moved = movedRow.takeIf { addon.id == moved },
                    changed = changedRow.takeIf { addon.id == changed },
                    tracking = tracking,
                    onOpenDetails = if (tracking != null) ({ detailsAddonId = addon.id }) else null,
                    rowFocusRequester = rowRequester,
                )
            }
        }
        PhoneSheet(
            visible = installing,
            title = "Add an add-on",
            dismiss = closeInstall,
            touch = !LocalPointerHover.current,
            closeEnabled = !formBusy,
            closeLabel = "Close add-on form",
            dragEnabled = !formBusy,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                AddonInstallForm(
                    address = address,
                    busy = busy || submission != null || installingPending,
                    install = submitInstall,
                    compact = true,
                    dismiss = closeInstall,
                    preview = preview?.takeIf { it.address == trimmedAddress },
                    allowTracking = allowTracking,
                    onAllowTrackingChange = { allowTracking = it },
                    overlapOptIn = overlapOptIn,
                    onOverlapOptInChange = { overlapOptIn = it },
                    previewing = previewing,
                    failure = previewError ?: installForm.failure,
                )
                if (formBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        val activeDetailsAddon = detailsAddonId?.let { id -> addons.firstOrNull { it.id == id } }
        val activeDetailsTracking = activeDetailsAddon?.let { addonTracking[it.id] }?.takeIf { it.tracking }
        if (activeDetailsAddon != null && activeDetailsTracking != null) {
            val trackingTarget = addonTrackingTarget(activeDetailsAddon.id)
            val trackingPending = mutations.isPending(trackingTarget)
            val trackingFailure = mutations.failure(trackingTarget)
            val closeDetails = {
                if (!trackingPending) {
                    returnFocusAddonId = activeDetailsAddon.id
                    detailsAddonId = null
                }
            }
            AddonDetailsOverlay(
                addon = activeDetailsAddon,
                tracking = activeDetailsTracking,
                sheet = detailsSheet,
                busy = busy,
                trackingPending = trackingPending,
                trackingFailure = trackingFailure,
                manageable = managementAvailable,
                profileChangesAvailable = profileChangesAvailable && setTrackingConsent != null,
                configurable = activeDetailsAddon.id in configurableAddons,
                setTrackingConsent = { consented, overlap -> setTrackingConsent?.invoke(activeDetailsAddon.id, consented, overlap) },
                retryTrackingConsent = if (mutations.canRetry(trackingTarget)) ({
                    retryTrackingConsent?.invoke(activeDetailsAddon.id) ?: mutations.retry(trackingTarget)
                }) else null,
                reconfigure = {
                    closeDetails()
                    configure(activeDetailsAddon.id)
                },
                remove = {
                    closeDetails()
                    removing = activeDetailsAddon
                },
                dismiss = closeDetails,
            )
        }
        removing?.let { selected ->
            val pending = mutations.isPending(addonTarget(selected.id))
            InputAlertDialog(
                onDismissRequest = { if (!busy && !pending) removing = null },
                title = { Text("Remove ${selected.name}?") },
                text = { Text(if (local) "This removes the add-on from every profile on this device." else "This removes the add-on from this account and its profiles.") },
                confirmButton = {
                    DangerConfirmButton("Remove", onClick = { if (!pending) { changed = selected.id; remove(selected.id); removing = null } },
                        enabled = !busy && !pending, pending = pending, pendingLabel = "Removing\u2026")
                },
                dismissButton = { TextButton(onClick = { removing = null }, enabled = !busy) { Text("Cancel") } },
            )
        }
    }
}

internal const val addonManagementUnavailable = "Add-on management is not available on this connection."
