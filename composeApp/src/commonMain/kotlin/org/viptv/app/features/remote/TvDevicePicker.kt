package org.viptv.app.features.remote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.*
import kotlinx.coroutines.launch
import org.viptv.app.components.Button
import org.viptv.app.components.ClampedText
import org.viptv.app.components.IconButton
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.closesOnBack
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.readsInFull
import org.viptv.app.features.settings.VizioSetupEngine
import org.viptv.app.features.settings.VizioTv
import org.viptv.app.features.settings.rememberVizioSetupEngine
import org.viptv.app.theme.Palette

private val PickerSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

@Composable
internal fun TvDevicePickerPanel(
    devices: List<VizioTv>,
    selectedOrigin: String?,
    onSelect: (VizioTv) -> Unit,
    onDetails: (VizioTv) -> Unit,
    onAdd: () -> Unit,
    onRefreshDevice: (VizioTv) -> Unit,
    onClose: () -> Unit,
    setupEngine: VizioSetupEngine? = null,
) {
    val engine = setupEngine ?: rememberVizioSetupEngine()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var offline by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun refresh() {
        if (refreshing || engine == null) return
        refreshing = true
        scope.launch {
            val unreachable = mutableSetOf<String>()
            for (device in devices) {
                val found = try {
                    engine.refresh(device)
                } catch (_: Exception) {
                    null
                }
                if (found == null) unreachable += device.origin
                else onRefreshDevice(device.copy(name = found.name, model = found.model ?: device.model))
            }
            offline = unreachable
            refreshing = false
        }
    }

    Box(Modifier.fillMaxSize().background(RemoteScrim).closesOnBack(close = onClose).pointerClickable { onClose() }) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.End) {
                IconButton({ onClose() }, Modifier.size(44.dp)) {
                    Icon(Lucide.X, "Close", Modifier.size(24.dp), tint = Palette.text)
                }
            }
            Text("Paired devices", color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp, modifier = Modifier.padding(top = 6.dp, bottom = 14.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Palette.surface)) {
                    devices.forEachIndexed { index, device ->
                        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.raised))
                        DeviceRow(device, device.origin == selectedOrigin, device.origin in offline,
                            select = { onSelect(device) }, details = { onDetails(device) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (refreshing) CircularProgress(20.dp)
                OutlinedButton({ refresh() }, Modifier.weight(1f), enabled = !refreshing && engine != null) {
                    Icon(Lucide.RefreshCw, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Refresh", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(onAdd, Modifier.weight(1f)) {
                    Icon(Lucide.Plus, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add a TV", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(device: VizioTv, selected: Boolean, offline: Boolean, select: () -> Unit, details: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 74.dp)
        .onFocusChanged { focused = it.hasFocus }
        .pointerClickable(onClickLabel = "Use ${device.name}") { select() }
        .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Palette.raised), contentAlignment = Alignment.Center) {
            Icon(Lucide.Tv, null, Modifier.size(22.dp), tint = Palette.text)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ClampedText(device.name, Modifier.readsInFull(focused), maxLines = 1, color = Palette.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            ClampedText(
                if (offline) "Offline" else device.model ?: device.origin.removePrefix("https://").substringBefore(":"),
                Modifier.readsInFull(focused), maxLines = 1, color = Palette.secondary, fontSize = 13.sp,
            )
        }
        if (selected) {
            Box(Modifier.size(26.dp).clip(CircleShape)
                .background(Palette.accent), contentAlignment = Alignment.Center) {
                Icon(Lucide.Check, "Selected", Modifier.size(16.dp), tint = RemoteOnLight)
            }
        }
        IconButton({ details() }, Modifier.size(40.dp)) {
            Icon(Lucide.Info, "About ${device.name}", Modifier.size(20.dp), tint = Palette.secondary)
        }
    }
}

@Composable
internal fun TvDeviceDetailsPanel(tv: VizioTv, onPairAgain: () -> Unit, onForget: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(RemoteScrim).closesOnBack(close = onClose).pointerClickable { onClose() }, contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().clip(PickerSheetShape).background(Palette.background).navigationBarsPadding()
            .pointerClickable {}.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tv.name, Modifier.weight(1f).readsInFull(true), color = Palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                IconButton({ onClose() }, Modifier.size(40.dp)) {
                    Icon(Lucide.X, "Close", Modifier.size(20.dp), tint = Palette.text)
                }
            }
            DetailRow("Model", tv.model ?: "Vizio TV")
            DetailRow("Address", tv.origin.removePrefix("https://"))
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onPairAgain, Modifier.weight(1f)) { Text("Pair again", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                Button(onForget, Modifier.weight(1f)) { Text("Forget", fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, color = Palette.secondary, fontSize = 13.sp, modifier = Modifier.width(78.dp))
        ClampedText(value, Modifier.weight(1f).readsInFull(true), maxLines = 1, color = Palette.text, fontSize = 15.sp)
    }
}

@Composable
private fun CircularProgress(size: androidx.compose.ui.unit.Dp) {
    androidx.compose.material3.CircularProgressIndicator(Modifier.size(size), color = Palette.accent, strokeWidth = 2.dp)
}
