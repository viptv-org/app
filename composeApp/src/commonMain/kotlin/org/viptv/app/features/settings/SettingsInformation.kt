package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.ScrollText
import org.viptv.app.components.BackControl
import org.viptv.app.components.FocusLazyColumn
import org.viptv.app.components.InputAlertDialog
import org.viptv.app.components.rememberPageListState
import org.viptv.app.components.Button
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.TextButton
import org.viptv.app.components.pageBottomClearance
import org.viptv.app.connection.openAccountAuthorization
import org.viptv.app.theme.Palette
import org.viptv.app.updates.*
import org.viptv.app.version.BuildVersion

internal const val FILLER_CREDIT = "Filler data: AnimeFillerList."
internal const val licenceSection = "Open-source licences"

@Composable
internal fun SettingsInformation(section: String, local: Boolean, address: String?, compact: Boolean = false,
    openSection: (String) -> Unit = {}) {
    org.viptv.app.components.TvFocusScroll(horizontal = false, contentPadding = settingsPanePadding(compact)) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(settingsPanePadding(compact)).pageBottomClearance(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (!compact) SettingsPaneTitle(if (section == "About") "About VIPTV" else section)
        when (section) {
            "Help" -> {
                HelpTopic("No titles or sources", "Enable the right integrations for your selected profile. Browsing and search integrations supply titles; stream integrations supply playable sources.")
                HelpTopic("A source will not play", "Choose another available source. Source availability can change independently of VIPTV. Your viewing position is saved while you watch.")
                HelpTopic("Watch on another device", "Sign in to the same server and select the same profile. Local mode keeps its library and progress on this device.")
                HelpTopic("Recover account access", "Use your username and saved recovery code on the server’s web sign-in page. Recovery changes your password, replaces the recovery code and signs out other sessions.")
                if (!local && address != null) ServerWebAction("Open server dashboard", address)
            }
            "About" -> {
                val version = LocalAppUpdater.current?.state?.collectAsState()?.value?.versionName
                Text("VIPTV", style = MaterialTheme.typography.titleLarge)
                SelectionContainer { Text(BuildVersion.displayLine(version), color = Palette.secondary) }
                LocalAppUpdater.current?.let { updater -> AppUpdateSettings(updater) }
                Text("Native clients can use local providers or connect to a server. Browsers use a server account.", color = Palette.secondary)
                Surface(shape = RoundedCornerShape(if (compact) 14.dp else 12.dp), color = Palette.surface) {
                    SettingsItem(licenceSection, Lucide.ScrollText) { openSection(licenceSection) }
                }
                Text(FILLER_CREDIT, color = Palette.tertiary)
                SkipTimeSources()
            }
        }
    } }
}

@Composable
internal fun LicenceListPage(compact: Boolean, back: () -> Unit) {
    var open by remember { mutableStateOf<LicenceWork?>(null) }
    val works = remember { licenceWorks(licenceBuild()) }
    val notices = rememberLicenceNotices()
    LaunchedEffect(open) { open?.let { notices.load(it) } }
    val radius = if (compact) 14.dp else 12.dp
    FocusLazyColumn(Modifier.fillMaxSize(), state = rememberPageListState(), contentPadding = settingsPanePadding(compact)) {
        if (!compact) item(key = "licence-header") {
            Row(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(bottom = 20.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BackControl(back, desktop = true)
                SettingsPaneTitle(licenceSection)
            }
        }
        itemsIndexed(works, key = { _, work -> work.name }) { index, work ->
            val first = index == 0
            val last = index == works.lastIndex
            val shape = RoundedCornerShape(topStart = if (first) radius else 0.dp, topEnd = if (first) radius else 0.dp,
                bottomStart = if (last) radius else 0.dp, bottomEnd = if (last) radius else 0.dp)
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(shape).background(Palette.surface)) {
                if (!first) HorizontalDivider(color = Palette.raised, thickness = 1.dp)
                SettingsItem(work.row, Lucide.ScrollText, subtitle = work.sources.joinToString("\n")) { open = work }
            }
        }
        item(key = "licence-bottom") { Spacer(Modifier.height(20.dp)) }
    }
    open?.let { work -> LicenceNoticeDialog(work, notices.of(work)) { open = null } }
}

@Composable
private fun LicenceNoticeDialog(work: LicenceWork, notice: LicenceNotice, dismiss: () -> Unit) {
    InputAlertDialog(onDismissRequest = dismiss, textScrolls = true, title = { Text(work.name) },
        text = { Box(Modifier.heightIn(max = 500.dp)) {
            when (notice) {
                LicenceNotice.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                LicenceNotice.Unreadable -> Text(LICENCE_UNREADABLE, color = Palette.danger)
                is LicenceNotice.Loaded -> SelectionContainer { Text(notice.text, Modifier.verticalScroll(rememberScrollState())) }
            }
        } }, confirmButton = { TextButton(dismiss) { Text("Close") } })
}

@Composable
private fun AppUpdateSettings(updater: AppUpdater) {
    val updates by updater.state.collectAsState()
    val lines = updateAboutLines(updates.status, updates.lastCheckMillis, updater.nowMillis())
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(lines.status, color = Palette.secondary)
        val status = updates.status
        if (status is UpdateStatus.Downloading && !status.paused) {
            LinearProgressIndicator(progress = { downloadPercent(status) / 100f }, color = Palette.accent, trackColor = Palette.raised,
                drawStopIndicator = {}, modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().height(6.dp).testTag("about-update-progress"))
        }
        lines.lastCheck?.let { Text(it, color = Palette.tertiary) }
        val label = updateActionLabel(status)
        val enabled = status != UpdateStatus.Checking && status !is UpdateStatus.Installing
        if (updateActionProminent(status)) Button(updater::settingsAction, enabled = enabled) { Text(label) }
        else OutlinedButton(updater::settingsAction, enabled = enabled) { Text(label) }
    }
}

@Composable
private fun HelpTopic(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, color = Palette.secondary)
    }
}

@Composable
internal fun ServerWebAction(label: String, address: String) {
    var failed by remember(address) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SelectionContainer { Text(address, color = Palette.secondary) }
        OutlinedButton({ try { openAccountAuthorization(address); failed = false } catch (_: Exception) { failed = true } }) { Text(label) }
        if (failed) Text("Open this address in a browser on your phone or computer.", color = Palette.secondary)
    }
}
