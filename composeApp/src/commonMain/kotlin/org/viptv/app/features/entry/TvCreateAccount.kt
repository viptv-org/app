package org.viptv.app.features.entry

import androidx.compose.foundation.Image
import org.viptv.app.components.SecureWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.composables.icons.lucide.*
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import io.ktor.http.URLBuilder
import org.viptv.app.components.Brand
import org.viptv.app.components.CredentialRules
import org.viptv.app.components.TvAction
import org.viptv.app.components.TvFocusScroll
import org.viptv.app.components.TvTextField
import org.viptv.app.connection.DEVICE_PAIRING_EXPIRED_MESSAGE
import org.viptv.app.connection.DevicePairingDisplay
import org.viptv.app.connection.SERVER_ADDRESS_ERROR
import org.viptv.app.connection.USERNAME_TAKEN
import org.viptv.app.connection.remoteOriginOrNull
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette

internal const val TV_CREATE_PHONE_BODY = "Scan this code with your phone to create your account. This TV signs in when you're done."

internal fun createAccountPairingUrl(qrUri: String, userCode: String): String =
    runCatching {
        URLBuilder(qrUri).apply {
            val digits = userCode.filter(Char::isDigit).ifEmpty { userCode }
            if (parameters["code"].isNullOrBlank() && digits.isNotBlank()) parameters["code"] = digits
            parameters["create"] = "1"
        }.buildString()
    }.getOrElse {
        val separator = if ('?' in qrUri) "&" else "?"
        "${qrUri}${separator}create=1"
    }

@Composable
internal fun TvCreateAccountChoice(scale: Float, usePhone: () -> Unit, useRemote: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestFocus() }
    Box(Modifier.fillMaxSize()) {
        Text("Create account", Modifier.offset(96.dp * scale, 96.dp * scale), fontSize = (56 * scale).sp, lineHeight = (64 * scale).sp,
            letterSpacing = (-1.12f * scale).sp, fontWeight = FontWeight.Bold)
        Column(Modifier.offset(96.dp * scale, 250.dp * scale).width(900.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            TvEntryOption(scale, "Use your phone", "Scan a QR code — quickest", first, usePhone) { tint ->
                Icon(Lucide.Smartphone, null, Modifier.size(32.dp * scale), tint)
            }
            TvEntryOption(scale, "Use the remote", null, null, useRemote) { tint ->
                Icon(Lucide.Tv, null, Modifier.size(32.dp * scale), tint)
            }
        }
        Column(Modifier.offset(1120.dp * scale, 250.dp * scale).width(704.dp * scale), verticalArrangement = Arrangement.spacedBy(22.dp * scale)) {
            Box(Modifier.fillMaxWidth().height(396.dp * scale).clip(RoundedCornerShape(18.dp * scale))) {
                AsyncImage(Res.getUri("files/entry/feature.jpg"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.6f)
                Box(Modifier.align(Alignment.BottomStart).padding(32.dp * scale)) { Brand(64.dp * scale, (72 * scale).sp, 18.dp * scale, (-2.88f * scale).sp, (72 * scale).sp) }
            }
            Text("Create an account on this server. You’ll receive a recovery code to keep somewhere safe.",
                color = Palette.secondary, fontSize = (26 * scale).sp, lineHeight = (38 * scale).sp)
        }
    }
}

@Composable
internal fun TvCreateAccountPhone(server: String, display: DevicePairingDisplay?, busy: Boolean, error: String?, scale: Float,
    serverChanged: (String) -> Unit, start: ((String) -> Unit)?, cancel: () -> Unit, back: () -> Unit, useRemote: () -> Unit,
    previewSession: TvPairingSession? = null) {
    val session = previewSession ?: display?.let {
        val createUrl = createAccountPairingUrl(it.qrUri, it.userCode)
        TvPairingSession(createUrl, createUrl.removePrefix("https://"), it.userCode,
            "${it.remainingSeconds / 60}:${(it.remainingSeconds % 60).toString().padStart(2, '0')}")
    }
    if (start == null) {
        val createSession = session?.let {
            val url = createAccountPairingUrl(it.qrUrl, it.code)
            it.copy(qrUrl = url, browserAddress = url.removePrefix("https://"))
        }
        TvCreateAccountPhoneBoard(scale, createSession, refresh = null, changeServer = null, busy = busy, error = error, useRemote = useRemote)
        return
    }
    DevicePairingRequest(server, serverChanged, start, cancel, back, television = true, scale = scale) { refresh, changeServer ->
        TvCreateAccountPhoneBoard(scale, session, refresh = refresh, changeServer = changeServer, busy = busy, error = error, useRemote = useRemote)
    }
}

@Composable
private fun TvCreateAccountPhoneBoard(scale: Float, session: TvPairingSession?, refresh: (() -> Unit)?,
    changeServer: (() -> Unit)?, busy: Boolean, error: String?, useRemote: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(30) { if (runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; withFrameNanos { } } }
    val failed = session == null && error == DEVICE_PAIRING_EXPIRED_MESSAGE
    Box(Modifier.fillMaxSize()) {
        Text("Create account", Modifier.offset(96.dp * scale, 96.dp * scale), fontSize = (56 * scale).sp,
            lineHeight = (64.4f * scale).sp, letterSpacing = (-1.12f * scale).sp, fontWeight = FontWeight.Bold)
        changeServer?.let {
            TvAction(Modifier.offset(1404.dp * scale, 96.dp * scale).size(420.dp * scale, 72.dp * scale), scale, activate = it) { tint ->
                Icon(Lucide.Server, null, Modifier.size(26.dp * scale), tint)
                Spacer(Modifier.width(12.dp * scale))
                Text("Use another server", color = tint, fontSize = (24 * scale).sp)
            }
        }
        Column(Modifier.offset(96.dp * scale, 236.dp * scale).width(760.dp * scale), verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            Text("Use your phone", fontSize = (30 * scale).sp, lineHeight = (40 * scale).sp, fontWeight = FontWeight.Bold)
            Text(TV_CREATE_PHONE_BODY, fontSize = (24 * scale).sp, lineHeight = (34 * scale).sp, color = Palette.secondary)
            Box(Modifier.padding(top = 6.dp * scale).size(340.dp * scale).background(Color.White, RoundedCornerShape(20.dp * scale)), contentAlignment = Alignment.Center) {
                if (session != null) Image(rememberQrCodePainter(session.qrUrl) { this.scale = .88f }, "Create account QR code",
                    Modifier.size(300.dp * scale))
                else if (busy) CircularProgressIndicator(color = Palette.background, modifier = Modifier.size(48.dp * scale))
                else Text("Sign-in code", color = Palette.background, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp)
            }
        }
        Box(Modifier.offset(959.dp * scale, 236.dp * scale).size(2.dp * scale, 560.dp * scale).background(Color.White.copy(alpha = .12f)))
        Box(Modifier.offset(930.dp * scale, 486.dp * scale).size(60.dp * scale).background(Palette.background, CircleShape)
            .border(2.dp * scale, Color.White.copy(alpha = .12f), CircleShape), contentAlignment = Alignment.Center) {
            Text("or", fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, color = Palette.secondary)
        }
        Column(Modifier.offset(1064.dp * scale, 236.dp * scale).width(760.dp * scale), verticalArrangement = Arrangement.spacedBy(20.dp * scale)) {
            Text("Use any browser", fontSize = (30 * scale).sp, lineHeight = (40 * scale).sp, fontWeight = FontWeight.Bold)
            FittedSingleLine(session?.browserAddress ?: if (busy) "Creating a code…" else "Your server",
                full = 32f * scale, lineHeight = 42f * scale, track = 0f, weight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth())
            Box(Modifier.width(640.dp * scale).heightIn(min = 104.dp * scale)
                .background(Color.White.copy(alpha = .08f), RoundedCornerShape(16.dp * scale))
                .border(1.dp * scale, Color.White.copy(alpha = .12f), RoundedCornerShape(16.dp * scale)), contentAlignment = Alignment.Center) {
                val code = session?.code ?: if (busy) "Waiting…" else "No code"
                FittedSingleLine(code, full = (if (session == null) 36f else 64f) * scale, lineHeight = 76f * scale,
                    track = 5.76f * scale, weight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp * scale))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp * scale)) {
                session?.expiryLabel?.let { Text("Code expires in $it", fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Color(0xFF8F8D89)) }
                refresh?.let { newCode ->
                    TvAction(Modifier.heightIn(min = 56.dp * scale), scale, requester = first, activate = newCode, cornerRadius = 10.dp * scale,
                        contentPadding = PaddingValues(horizontal = 20.dp * scale, vertical = 10.dp * scale)) { tint ->
                        Icon(Lucide.RotateCcw, null, Modifier.size(22.dp * scale), tint); Spacer(Modifier.width(10.dp * scale))
                        Text(if (failed) "Try again" else "New code", color = tint, fontSize = (22 * scale).sp, lineHeight = (28 * scale).sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            TvAction(Modifier.width(420.dp * scale).heightIn(min = 72.dp * scale), scale, requester = if (refresh == null) first else null,
                activate = useRemote, contentPadding = PaddingValues(horizontal = 28.dp * scale, vertical = 12.dp * scale)) { tint ->
                Icon(Lucide.Tv, null, Modifier.size(26.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                Text("Use the remote", color = tint, fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.offset(96.dp * scale, 910.dp * scale), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp * scale)) {
            if (session != null) Box(Modifier.size(12.dp * scale).background(Palette.accent, CircleShape))
            Text(error ?: if (session == null) { if (busy) "Creating your sign-in code…" else "Request a sign-in code to continue." } else "Waiting for you to sign in…",
                fontSize = (24 * scale).sp, modifier = Modifier.width(860.dp * scale), maxLines = 2,
                lineHeight = (34 * scale).sp, color = if (error == null) Palette.secondary else Palette.danger)
        }
    }
}

@Composable
private fun FittedSingleLine(text: String, full: Float, lineHeight: Float, track: Float, weight: FontWeight, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterStart) {
        val density = LocalDensity.current
        val measured = rememberTextMeasurer().measure(text, LocalTextStyle.current.merge(TextStyle(fontSize = full.sp, letterSpacing = track.sp, fontWeight = weight)),
            softWrap = false, constraints = Constraints()).size.width
        val available = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val fitted = if (measured > available) full * (available / measured) else full
        var size by remember(text, full, fitted) { mutableFloatStateOf(fitted) }
        Text(text, softWrap = false, maxLines = 1, fontSize = size.sp, lineHeight = (lineHeight * (size / full).coerceIn(.35f, 1f)).sp,
            letterSpacing = (track * (size / full).coerceIn(.35f, 1f)).sp, fontWeight = weight,
            onTextLayout = { layout ->
                val shrunk = size * 0.95f
                if (layout.didOverflowWidth && shrunk >= full * 0.15f) size = shrunk
            })
    }
}

@Composable
internal fun TvCreateAccountRemote(origin: String, busy: Boolean, error: String?, scale: Float,
    register: (String, String, String, String) -> Unit, serverChanged: (String) -> Unit = {}, usePhone: () -> Unit = {}) {
    SecureWindow()
    var server by remember(origin) { mutableStateOf(origin) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var serverDialog by remember { mutableStateOf(origin.isBlank()) }
    var username by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf<String?>(null) }
    val usernameField = remember { FocusRequester() }
    val nameField = remember { FocusRequester() }
    val passwordField = remember { FocusRequester() }
    val confirmField = remember { FocusRequester() }
    val createButton = remember { FocusRequester() }

    val taken = error == USERNAME_TAKEN && submitted == username.trim()
    val userRule = CredentialRules.username(username)
    val nameRule = CredentialRules.displayName(displayName)
    val passwordRule = CredentialRules.password(password)
    val confirmRule = CredentialRules.confirmation(password, confirmation)
    val valid = userRule.valid && nameRule.valid && passwordRule.valid && confirmRule.valid && !taken &&
        !busy && remoteOriginOrNull(server) != null
    val submit: () -> Unit = {
        if (valid) {
            submitted = username.trim()
            register(server, username, displayName, password)
        }
    }

    LaunchedEffect(taken) {
        if (taken) repeat(30) {
            if (runCatching { usernameField.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            withFrameNanos { }
        }
    }

    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 96.dp * scale, vertical = 48.dp * scale)) {
        Text("Use the remote", fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.tertiary, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp * scale))
        Text(CREATE_ACCOUNT_HEADING, fontSize = (48 * scale).sp, lineHeight = (56 * scale).sp, letterSpacing = (-.96f * scale).sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp * scale))
        Text("Create an account on this server. You’ll receive a recovery code to keep somewhere safe.",
            fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary)
        Spacer(Modifier.height(24.dp * scale))
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(56.dp * scale)) {
            TvFocusScroll(horizontal = false) {
                Column(Modifier.weight(1.85f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp * scale)) {
                    TvAccountInput("Username", username, { username = it.take(320) }, scale, enabled = !busy,
                        error = if (taken) USERNAME_TAKEN else userRule.error, hint = if (taken) null else userRule.hint,
                        imeAction = ImeAction.Next, submit = { nameField.requestFocus() }, requester = usernameField,
                        focusOnEnter = !serverDialog, down = nameField)
                    TvAccountInput("Display name", displayName, { displayName = it.take(160) }, scale, enabled = !busy,
                        error = nameRule.error, hint = nameRule.hint,
                        imeAction = ImeAction.Next, submit = { passwordField.requestFocus() }, requester = nameField, down = passwordField)
                    TvAccountInput("Password", password, { password = it.take(512) }, scale, enabled = !busy, secret = !visible,
                        error = passwordRule.error, hint = passwordRule.hint,
                        imeAction = ImeAction.Next, submit = { confirmField.requestFocus() }, requester = passwordField, down = confirmField)
                    TvAccountInput("Confirm password", confirmation, { confirmation = it.take(512) }, scale, enabled = !busy, secret = !visible,
                        error = confirmRule.error, hint = null,
                        imeAction = ImeAction.Done, submit = submit, requester = confirmField, down = createButton)
                }
            }
            Column(Modifier.width(520.dp * scale), verticalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, primary = true, requester = createButton,
                    enabled = valid, keepFocus = true, activate = submit, contentPadding = PaddingValues(horizontal = 28.dp * scale, vertical = 12.dp * scale)) { tint ->
                    Icon(Lucide.ArrowRight, null, Modifier.size(26.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                    Text("Create account", fontSize = (26 * scale).sp, lineHeight = (32 * scale).sp, fontWeight = FontWeight.Bold, color = tint)
                }
                TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, enabled = !busy, activate = { visible = !visible },
                    contentPadding = PaddingValues(horizontal = 28.dp * scale, vertical = 12.dp * scale)) { tint ->
                    Icon(if (visible) Lucide.EyeOff else Lucide.Eye, null, Modifier.size(26.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                    Text(if (visible) "Hide password" else "Show password", fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold, color = tint)
                }
                Text("Typing with a remote is slow. Scanning a code with your phone is quicker.", Modifier.padding(top = 8.dp * scale),
                    fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp, color = Palette.secondary)
                TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, enabled = !busy, activate = usePhone,
                    contentPadding = PaddingValues(horizontal = 28.dp * scale, vertical = 12.dp * scale)) { tint ->
                    Icon(Lucide.Smartphone, null, Modifier.size(26.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                    Text("Use your phone", fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold, color = tint)
                }
                TvAction(Modifier.fillMaxWidth().heightIn(min = 72.dp * scale), scale, enabled = !busy,
                    activate = { serverError = null; serverDialog = true },
                    contentPadding = PaddingValues(horizontal = 28.dp * scale, vertical = 12.dp * scale)) { tint ->
                    Icon(Lucide.Server, null, Modifier.size(26.dp * scale), tint); Spacer(Modifier.width(12.dp * scale))
                    Text("Use another server", fontSize = (24 * scale).sp, lineHeight = (30 * scale).sp, fontWeight = FontWeight.Bold, color = tint)
                }
                error.takeUnless { taken || error == USERNAME_TAKEN }?.let {
                    Text(it, color = Palette.danger, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
                }
                if (busy) Text("Creating account…", color = Palette.secondary, fontSize = (22 * scale).sp, lineHeight = (30 * scale).sp)
            }
        }
    }
    if (serverDialog) TvServerAddressDialog(server, serverError, scale, dismiss = { serverDialog = false },
        change = { server = it; serverError = null },
        accept = {
            val selected = remoteOriginOrNull(server)
            if (selected == null) serverError = SERVER_ADDRESS_ERROR
            else { server = selected; serverChanged(selected); serverError = null; serverDialog = false }
        })
}

@Composable
private fun TvAccountInput(label: String, value: String, onValueChange: (String) -> Unit, scale: Float, enabled: Boolean,
    secret: Boolean = false, error: String? = null, hint: String? = null, imeAction: ImeAction, submit: () -> Unit,
    requester: FocusRequester, focusOnEnter: Boolean = false, down: FocusRequester? = null) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp * scale)) {
        TvTextField(value, onValueChange, scale, Modifier.fillMaxWidth(), label = label, enabled = enabled,
            invalid = error != null, secret = secret, imeAction = imeAction, submit = submit, requester = requester,
            focusOnEnter = focusOnEnter, down = down)
        val note = error ?: hint
        note?.let {
            Text(it, color = if (error != null) Palette.danger else Palette.secondary,
                fontSize = (20 * scale).sp, lineHeight = (26 * scale).sp)
        }
    }
}
