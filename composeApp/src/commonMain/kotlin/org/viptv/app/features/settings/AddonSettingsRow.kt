package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import org.viptv.app.components.IconButton
import org.viptv.app.components.LocalPendingMutation
import org.viptv.app.components.MutationFailure
import org.viptv.app.components.MutationSpinner
import org.viptv.app.components.Switch
import org.viptv.app.components.TextButton
import org.viptv.app.components.TitleActionRow
import org.viptv.app.components.WrappingActions
import org.viptv.app.components.pageRow
import org.viptv.app.components.minimumTapTarget
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerToggleable
import org.viptv.app.components.requestFocusWhenPlaced
import org.viptv.app.connection.AddonTrackingStatus
import org.viptv.app.state.ADDON_ORDER_TARGET
import org.viptv.app.state.addonTarget
import org.viptv.app.theme.Palette
import org.viptv.engine.wire.IntegrationConnection

internal const val ADDON_TARGET_ROW_TAG = "addon-target-row"

internal class AddonRowReorder(val up: (() -> Unit)?, val down: (() -> Unit)?)

@Composable
internal fun AddonSettingsRow(
    addon: IntegrationConnection,
    enabled: Boolean,
    busy: Boolean,
    manageable: Boolean,
    toggle: (Boolean) -> Unit,
    remove: () -> Unit,
    logo: String? = null,
    highlighted: Boolean = false,
    focusRequester: FocusRequester? = null,
    configurable: Boolean = false,
    reconfigure: () -> Unit = {},
    profileChangesAvailable: Boolean = manageable,
    compact: Boolean = false,
    reorder: AddonRowReorder? = null,
    moved: BringIntoViewRequester? = null,
    changed: BringIntoViewRequester? = null,
    tracking: AddonTrackingStatus? = null,
    onOpenDetails: (() -> Unit)? = null,
    rowFocusRequester: FocusRequester? = null,
) {
    val pending = LocalPendingMutation.current.isPending(addonTarget(addon.id))
    val shape = RoundedCornerShape(14.dp)
    val actions: @Composable RowScope.() -> Unit = {
        if (pending) MutationSpinner(20.dp, color = Palette.secondary)
        if (manageable && configurable) TextButton(onClick = reconfigure, enabled = !busy && !pending) { Text("Reconfigure", color = Palette.secondary) }
        if (manageable) TextButton(onClick = remove, enabled = !busy && !pending) { Text("Remove", color = Palette.secondary) }
    }
    val hasActions = pending || manageable
    val showTracking = tracking?.tracking == true
    val bodyClick = onOpenDetails?.takeIf { reorder == null && showTracking }
    Surface(
        color = if (highlighted) Palette.raised else Palette.surface,
        shape = shape,
        modifier = if (highlighted) Modifier.border(2.dp, Palette.accent, shape).testTag(ADDON_TARGET_ROW_TAG) else Modifier,
    ) {
        Column(
            Modifier.pageRow().then(if (moved == null) Modifier else Modifier.bringIntoViewRequester(moved))
                .then(if (changed == null) Modifier else Modifier.bringIntoViewRequester(changed)).fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Row(
                    modifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AddonLogoTile(
                        logo,
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Palette.raised),
                        Modifier.padding(4.dp),
                    ) { Icon(Lucide.Puzzle, null, Modifier.size(24.dp)) }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(addon.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (showTracking && tracking != null) {
                            AddonTrackingBadge(tracking)
                        }
                        Text(
                            if (!addon.enabled) "Disabled for this account" else addon.providesSummary(),
                            fontSize = 13.sp,
                            color = Palette.secondary,
                        )
                    }
                }
            }
            val bodyModifier = Modifier
                .then(if (rowFocusRequester != null) Modifier.focusRequester(rowFocusRequester) else Modifier)
                .then(
                    if (bodyClick != null) {
                        Modifier.pointerClickable(
                            enabled = !busy,
                            role = Role.Button,
                            shape = RoundedCornerShape(10.dp),
                            onClick = bodyClick,
                        )
                    } else Modifier
                )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (reorder != null) {
                    body(Modifier.weight(1f).then(bodyModifier))
                    IconButton(onClick = { reorder.up?.invoke() }, enabled = reorder.up != null) {
                        Icon(Lucide.ChevronUp, "Move ${addon.name} up", Modifier.size(22.dp))
                    }
                    IconButton(onClick = { reorder.down?.invoke() }, enabled = reorder.down != null) {
                        Icon(Lucide.ChevronDown, "Move ${addon.name} down", Modifier.size(22.dp))
                    }
                    return@Row
                }
                val enableSwitch: @Composable () -> Unit = {
                    if (profileChangesAvailable) {
                        val switchEnabled = !busy && !pending && addon.enabled && addon.capabilities.isNotEmpty()
                        Box(
                            Modifier.minimumTapTarget()
                                .then(if (focusRequester == null) Modifier else focusRequester.requestFocusWhenPlaced())
                                .pointerToggleable(enabled, switchEnabled, role = Role.Switch) { toggle(it) }
                                .semantics(mergeDescendants = true) { contentDescription = "Enable ${addon.name} for this profile" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Switch(
                                enabled,
                                null,
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.accent, checkedThumbColor = Palette.background),
                                enabled = switchEnabled,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }
                if (compact) TitleActionRow(
                    title = { body(Modifier.fillMaxWidth().then(bodyModifier)) },
                    modifier = Modifier.fillMaxWidth(),
                    actions = { enableSwitch() },
                ) else TitleActionRow(
                    title = { body(Modifier.fillMaxWidth().then(bodyModifier)) },
                    modifier = Modifier.weight(1f),
                    actions = {
                        actions()
                        enableSwitch()
                    },
                )
            }
            if (compact && hasActions && reorder == null) {
                WrappingActions(Modifier.fillMaxWidth(), actions = actions)
            }
            MutationFailure(addonTarget(addon.id))
            if (moved != null) MutationFailure(ADDON_ORDER_TARGET)
        }
    }
}
