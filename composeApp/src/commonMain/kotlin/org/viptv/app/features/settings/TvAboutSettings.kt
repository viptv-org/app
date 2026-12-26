package org.viptv.app.features.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.components.InputPopup
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusColumn
import org.viptv.app.theme.Palette
import org.viptv.app.updates.*
import org.viptv.app.version.BuildVersion

private enum class TvAboutPanel { Build, Connection, Diagnostics, Privacy, Licences }

@Composable
internal fun TvAboutSettings(local: Boolean, address: String?, profileName: String?, addonCount: Int, enabledCount: Int,
    error: String?, notice: String?, scale: Float, initial: FocusRequester, sidebar: FocusRequester,
    openDashboard: (() -> Unit)? = null) {
    var panel by remember { mutableStateOf<TvAboutPanel?>(null) }
    val licences = remember { FocusRequester() }
    var restoreLicences by remember { mutableStateOf(false) }
    val works = remember { licenceWorks(licenceBuild()) }
    val notices = rememberLicenceNotices()
    val updater = LocalAppUpdater.current
    val updates = updater?.state?.collectAsState()?.value
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp * scale)) {
        TvSettingsHeading("About", scale)
        TvSettingsRow("Version", BuildVersion.display(updates?.versionName), scale, requester = initial, left = sidebar) { panel = TvAboutPanel.Build }
        if (updater != null && updates != null) {
            val lines = updateAboutLines(updates.status, updates.lastCheckMillis, updater.nowMillis())
            TvSettingsRow(updateActionLabel(updates.status), subtitle = lines.status, scale = scale,
                value = lines.lastCheck, left = sidebar, rowHeight = 112) { updater.settingsAction() }
        }
        TvSettingsRow("Connected to", scale = scale, value = if (local) "Local mode" else address ?: "Not connected", left = sidebar) {
            panel = TvAboutPanel.Connection }
        TvSettingsRow("Send diagnostics", scale = scale, left = sidebar) {
            panel = TvAboutPanel.Diagnostics }
        TvSettingsRow("Privacy", scale = scale, left = sidebar) { panel = TvAboutPanel.Privacy }
        TvSettingsRow("Open-source licences", scale = scale, requester = licences, left = sidebar) { panel = TvAboutPanel.Licences }
        Column(Modifier.padding(top = 16.dp * scale), verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            Text(FILLER_CREDIT, color = Palette.tertiary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)
            SkipTimeSources(television = true, scale = scale)
            Text("This product uses the TMDB API but is not endorsed or certified by TMDB.", color = Palette.tertiary,
                fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)
        }
    }
    panel?.let { open ->
        TvAboutPanelContent(open, local, address, profileName, addonCount, enabledCount, error, notice, scale,
            works, notices, openDashboard) {
            restoreLicences = open == TvAboutPanel.Licences
            panel = null
        }
    }
    LaunchedEffect(panel, restoreLicences) {
        if (panel != null || !restoreLicences) return@LaunchedEffect
        restoreLicences = false
        repeat(30) {
            if (runCatching { licences.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            withFrameNanos { }
        }
    }
}

@Composable
private fun TvAboutPanelContent(panel: TvAboutPanel, local: Boolean, address: String?, profileName: String?,
    addonCount: Int, enabledCount: Int, error: String?, notice: String?, scale: Float,
    works: List<LicenceWork>, notices: LicenceNotices, openDashboard: (() -> Unit)?, dismiss: () -> Unit) {
    when (panel) {
        TvAboutPanel.Build -> AboutDialogFrame("Build", scale, dismiss) {
            val updater = LocalAppUpdater.current
            val updates = updater?.state?.collectAsState()?.value
            AboutParagraph("VIPTV ${BuildVersion.display(updates?.versionName)}", scale)
            val fallback = if (updater?.hasBuiltInFeed == true) " Without a server, or when it can’t be reached or publishes no updates, they come from an address built into this app." else ""
            AboutParagraph(if (updates != null) "Updates come from the server you are signed in to.$fallback VIPTV checks when you open the app or come back to it, never while you watch. When a new build is out it asks first and downloads it only after you choose Update."
                else "Experimental native build. There is no update check in this build: updates are installed with a new build.",
                scale, Palette.secondary)
            AboutParagraph("The application is licensed under the GNU General Public License v2. The bundled notices are listed under Open-source licences.",
                scale, Palette.secondary)
        }
        TvAboutPanel.Connection -> AboutDialogFrame("Connection", scale, dismiss) {
            val server = address
            if (local) {
                AboutParagraph("Local mode", scale)
                AboutParagraph("This TV keeps its own profiles, provider connections, My List and progress on this device. There is no server to open.",
                    scale, Palette.secondary)
            } else {
                AboutParagraph(if (server == null) "Not connected to a server" else "Signed in to", scale)
                if (server != null) SelectionContainer {
                    Text(server, color = Palette.text, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp) }
                val open = openDashboard
                if (open != null) {
                    var failed by remember { mutableStateOf(false) }
                    TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, ring = false, activate = {
                        try { open(); failed = false } catch (_: Exception) { failed = true }
                    }) { Text("Open server dashboard", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.SemiBold) }
                    if (failed) AboutParagraph("Open the address above in a browser on your phone or computer.", scale, Palette.secondary)
                }
            }
        }
        TvAboutPanel.Diagnostics -> AboutDialogFrame("Diagnostics report", scale, dismiss) {
            AboutDetail("App version", BuildVersion.display(LocalAppUpdater.current?.state?.collectAsState()?.value?.versionName), scale)
            AboutDetail("Connection", if (local) "Local mode" else address ?: "Not connected", scale)
            AboutDetail("Profile", profileName ?: "No profile selected", scale)
            AboutDetail("Add-ons", "$enabledCount of $addonCount enabled", scale)
            error?.let { AboutDetail("Last error", it, scale) }
            notice?.let { AboutDetail("Last message", it, scale) }
            AboutParagraph("Nothing is uploaded from this TV. This build has no diagnostics endpoint, so this list is the whole report.",
                scale, Palette.secondary)
        }
        TvAboutPanel.Privacy -> AboutDialogFrame("Privacy", scale, dismiss) {
            AboutParagraph(if (local) "Profiles, add-on addresses and credentials, My List and viewing progress stay on this TV."
                else "Profiles, My List and viewing progress are stored on the server you signed in to.", scale)
            AboutParagraph("Add-on credentials and signed-in sessions are kept in this device’s secret store. Artwork is downloaded from the metadata sources your add-ons use and cached on this device.",
                scale, Palette.secondary)
            val updateCheck = if (LocalAppUpdater.current?.hasBuiltInFeed == true) " An update check can also go to the address built into this app, and says nothing about what you watch." else ""
            AboutParagraph("This build has no analytics, advertising or crash reporting. Nothing about how you watch leaves the app except the requests your add-ons and signed-in server need.$updateCheck",
                scale, Palette.secondary)
        }
        TvAboutPanel.Licences -> TvLicencePanel(works, notices, scale, dismiss)
    }
}

@Composable
private fun AboutDialogFrame(title: String, scale: Float, dismiss: () -> Unit, width: Dp = 880.dp,
    content: @Composable ColumnScope.() -> Unit) {
    val close = remember { FocusRequester() }
    InputPopup(onDismissRequest = dismiss) {
        TvFocusColumn(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
                Column(Modifier.width(width * scale).clip(RoundedCornerShape(24.dp * scale)).background(Color(0xFF202023))
                    .padding(horizontal = 48.dp * scale, vertical = 44.dp * scale),
                    verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                    Text(title, fontSize = (44 * scale).sp, lineHeight = (53 * scale).sp, letterSpacing = (-0.88f * scale).sp,
                        fontWeight = FontWeight.Bold)
                    content()
                    TvAction(Modifier.widthIn(min = 220.dp * scale).heightIn(min = 72.dp * scale), scale, requester = close, activate = dismiss) {
                        Text("Close", color = it, fontSize = (26 * scale).sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        LaunchedEffect(Unit) { close.requestFocus() }
    }
}

@Composable
private fun AboutParagraph(text: String, scale: Float, color: Color = Palette.body) {
    Text(text, color = color, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp)
}

@Composable
private fun AboutDetail(label: String, value: String, scale: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
        Text(label, Modifier.width(190.dp * scale), color = Palette.secondary,
            fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
        Text(value, Modifier.weight(1f), color = Palette.text,
            fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
    }
}
