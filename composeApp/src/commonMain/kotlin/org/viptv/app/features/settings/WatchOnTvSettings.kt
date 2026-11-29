package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.Lucide
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.theme.Palette

@Composable
internal fun WatchOnTvSettings(state: WatchOnTvState, compact: Boolean, back: () -> Unit) {
    val engine = rememberVizioSetupEngine()
    val repair = state.repairTv
    val setup = state.adding || repair != null || state.devices.isEmpty()
    if (setup) {
        if (engine == null) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Watch on TV isn't available on this device.", color = Palette.secondary, fontSize = 15.sp)
                Text(watchOnTvSubtitle, color = Palette.tertiary, fontSize = 13.sp)
            }
            return
        }
        WatchOnTvSetupFlow(
            engine, compact,
            back = {
                state.clearRepair()
                state.clearAdd()
                back()
            },
            onPaired = { tv ->
                state.clearRepair()
                state.clearAdd()
                state.addOrSelect(tv)
            },
            pairAgain = repair,
            onCancel = {
                state.clearRepair()
                state.clearAdd()
                if (state.devices.isEmpty()) back()
            },
        )
        return
    }
    val selected = state.selected
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 12.dp).pageBottomClearance(),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Paired TVs", color = Palette.tertiary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Palette.surface) {
            Column {
                state.devices.forEachIndexed { index, device ->
                    if (index > 0) Divider()
                    SettingsItem(
                        label = device.name,
                        icon = Lucide.Tv,
                        subtitle = device.model ?: device.origin.removePrefix("https://").substringBefore(":"),
                        value = if (device.origin == selected?.origin) "Selected" else null,
                        action = { state.select(device.origin) },
                    )
                }
            }
        }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = Palette.surface) {
            Column {
                SettingsItem("Add a TV", Lucide.Plus, subtitle = "Pair another Vizio TV", action = state::beginAdd)
                selected?.let { tv ->
                    Divider()
                    SettingsItem("Pair again", Lucide.RefreshCw, subtitle = "${tv.name} shows a new PIN", action = { state.beginRepair(tv) })
                    Divider()
                    SettingsDangerItem("Forget ${tv.name}", Lucide.LogOut) { state.remove(tv.origin) }
                }
            }
        }
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).padding(horizontal = 16.dp)) {
        Box(Modifier.fillMaxSize().background(Palette.raised))
    }
}
