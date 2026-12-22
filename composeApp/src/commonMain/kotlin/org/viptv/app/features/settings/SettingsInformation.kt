package org.viptv.app.features.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.viptv.app.components.pageBottomClearance
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.viptv.app.connection.openAccountAuthorization
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette
import org.viptv.app.components.Button
import org.viptv.app.components.OutlinedButton
import org.viptv.app.components.TextButton
import org.viptv.app.updates.*
import org.viptv.app.version.BuildVersion

internal const val FILLER_CREDIT = "Filler data: AnimeFillerList."

@Composable
internal fun SettingsInformation(section: String, local: Boolean, address: String?, compact: Boolean = false) {
    var license by remember { mutableStateOf<String?>(null) }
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
                Text("Application and font notices", style = MaterialTheme.typography.titleMedium)
                OutlinedButton({ license = "application" }) { Text("Application license") }
                TextButton({ license = "onest" }) { Text("Onest font license") }
                TextButton({ license = "bricolage-grotesque" }) { Text("Bricolage Grotesque font license") }
                TextButton({ license = "live-photography" }) { Text("Live sport photography") }
                Text("Third-party notices", style = MaterialTheme.typography.titleMedium)
                Text(THIRD_PARTY_INTRO, color = Palette.secondary)
                thirdPartyNotices.forEach { notice ->
                    Column {
                        TextButton({ license = notice.path }) { Text("${notice.name} — ${notice.licence}") }
                        Text(notice.source, Modifier.padding(horizontal = 12.dp), color = Palette.tertiary, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(FILLER_CREDIT, color = Palette.tertiary)
            }
        }
    } }
    license?.let { key -> LicenseNotice(key) { license = null } }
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

@Composable
private fun LicenseNotice(key: String, dismiss: () -> Unit) {
    var text by remember(key) { mutableStateOf<String?>(null) }
    var failed by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) { try { text = Res.readBytes("files/licenses/$key.txt").decodeToString() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("License notice") },
        text = { Box(Modifier.heightIn(max = 500.dp)) {
            if (text != null) SelectionContainer { Text(requireNotNull(text), Modifier.verticalScroll(rememberScrollState())) }
            else if (failed) Text("The packaged notice could not be opened.", color = Palette.danger)
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        } }, confirmButton = { TextButton(dismiss) { Text("Close") } })
}
