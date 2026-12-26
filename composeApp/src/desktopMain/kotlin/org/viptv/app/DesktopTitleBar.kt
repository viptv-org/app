package org.viptv.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import java.awt.event.MouseEvent
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import org.viptv.app.components.FieldText
import org.viptv.app.components.fieldGetsFocusBack
import org.viptv.app.features.player.LocalDesktopPlayerKeyHost
import org.viptv.app.features.search.SEARCH_PLACEHOLDER
import org.viptv.app.resources.Res
import org.viptv.app.resources.bricolage
import org.viptv.app.state.ApplicationState
import org.viptv.app.components.DesktopBreakpoints
import org.viptv.app.components.BrandMark
import org.viptv.app.components.insetFocusOutline
import org.viptv.app.components.isKeyboardFocusVisible
import org.viptv.app.state.Screen
import org.viptv.app.theme.Palette
import org.viptv.app.components.pointerClickable
import org.viptv.app.components.pointerHovered
import org.viptv.app.components.responseSpec

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DesktopTitleBar(
    state: ApplicationState,
    mac: Boolean,
    navigate: (Screen) -> Unit,
    search: (String) -> Unit,
    menu: () -> Unit,
    minimize: () -> Unit,
    maximize: () -> Unit,
    close: () -> Unit,
    dragModifier: Modifier,
    back: (() -> Unit)? = null,
    forward: (() -> Unit)? = null,
    cast: (() -> Unit)? = null,
    remote: (() -> Unit)? = null,
    maximized: Boolean = false,
    onDoubleClick: () -> Unit = {},
    submit: () -> Unit = {},
    windowOnly: Boolean = false,
) {
    val simple = windowOnly || state.screen in listOf(Screen.Connect, Screen.Profiles, Screen.ProfilePin, Screen.ProfileEdit)
    val player = state.screen == Screen.Player
    val barHeight = if (simple) 40.dp else 48.dp
    var text by remember { mutableStateOf(FieldText(TextFieldValue(state.searchTerm), state.searchTerm)) }
    text = text.following(state.searchTerm)
    var searchFocused by remember { mutableStateOf(false) }
    val playerKeys = LocalDesktopPlayerKeyHost.current
    DisposableEffect(playerKeys) { onDispose { playerKeys?.textInputFocused = false } }
    val searchFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val currentDoubleClick by rememberUpdatedState(onDoubleClick)
    BoxWithConstraints(Modifier.fillMaxWidth().height(barHeight).background(Palette.background).then(dragModifier)
        .onPointerEvent(PointerEventType.Release) { event ->
            if (event.button == PointerButton.Primary && event.changes.none { it.isConsumed } &&
                (event.nativeEvent as? MouseEvent)?.clickCount == 2) currentDoubleClick()
        }) {
        val narrow = maxWidth < DesktopBreakpoints.narrowMax
        val mini = maxWidth < DesktopBreakpoints.miniMax
        DisposableEffect(playerKeys, simple, player, narrow) {
            playerKeys?.focusSearch = when {
                simple || player -> null
                narrow -> ({ navigate(Screen.Search) })
                else -> ({ searchFocus.requestFocus() })
            }
            onDispose { playerKeys?.focusSearch = null }
        }
        Row(Modifier.align(Alignment.CenterStart).fillMaxHeight().padding(start = if (simple) 14.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (mac) {
                Spacer(Modifier.width(MacTrafficLightsWidth))
                if (simple) Spacer(Modifier.width(8.dp))
            }
            if (simple) {
                DesktopBrand()
            } else {
                if (narrow) ChromeButton(ChromeIcon.Menu, "Menu", Palette.text, menu)
                ChromeButton(ChromeIcon.Back, "Back", Palette.secondary, onClick = back)
                ChromeButton(ChromeIcon.Forward, "Forward", Palette.secondary, onClick = forward)
                if (!mac && !narrow) { Spacer(Modifier.width(4.dp)); DesktopBrand() }
            }
        }
        if (!simple && !player) {
            if (narrow) {
                ChromeButton(ChromeIcon.Search, "Search", Palette.text, { navigate(Screen.Search) },
                    Modifier.align(Alignment.Center))
            } else {
                val searchWidth = minOf(460.dp, maxWidth * .36f)
                val searchHover = remember { MutableInteractionSource() }
                val searchHovered by searchHover.collectIsHoveredAsState()
                val searchFill by animateColorAsState(if (searchHovered) SearchFieldHover else SearchField, responseSpec(), label = "Search field fill")
                Row(Modifier.align(Alignment.Center).width(searchWidth).height(32.dp)
                    .hoverable(searchHover)
                    .onFocusChanged {
                        searchFocused = it.hasFocus
                        playerKeys?.textInputFocused = it.hasFocus
                    }
                    .insetFocusOutline(searchFocused, 8.dp, width = 2.dp, keyboardOnly = false)
                    .background(searchFill, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    DesktopChromeIcon(ChromeIcon.Search, Palette.text, Modifier.size(16.dp))
                    BasicTextField(text.field, { next ->
                        val edited = next.text != text.field.text
                        text = text.edit(next)
                        if (edited) {
                            if (next.text.isNotEmpty()) navigate(Screen.Search)
                            search(next.text)
                        }
                    },
                        Modifier.weight(1f).fieldGetsFocusBack().focusRequester(searchFocus)
                            .onPreviewKeyEvent { event ->
                                if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                                    Key.Enter, Key.NumPadEnter -> { submit(); true }
                                    Key.Escape -> {
                                        // Esc dismisses search: clear the query, drop focus and leave the results page so the content gets focus back.
                                        text = text.edit(TextFieldValue("")); search(""); focusManager.clearFocus()
                                        // Return to the page search was opened from, not to the details route's return target.
                                        if (state.screen == Screen.Search) (back ?: { navigate(Screen.Home) })()
                                        else playerKeys?.requestFocus?.invoke()
                                        true
                                    }
                                    else -> false
                                }
                            },
                        singleLine = true, cursorBrush = SolidColor(Palette.text),
                        textStyle = TextStyle(color = Palette.text, fontSize = 13.sp,
                            fontFamily = MaterialTheme.typography.bodyMedium.fontFamily),
                        decorationBox = { inner ->
                            Box {
                                if (text.field.text.isEmpty()) Text(SEARCH_PLACEHOLDER, color = Palette.secondary, fontSize = 13.sp)
                                inner()
                            }
                        })
                    if (text.field.text.isNotEmpty()) TitleBarHit("Clear search", { text = text.edit(TextFieldValue("")); search(""); focusManager.clearFocus() },
                        Modifier.size(20.dp), radius = 10.dp, hover = Color(0xFF34343A)) {
                        Icon(Lucide.X, "Clear search", Modifier.size(14.dp), tint = Palette.secondary)
                    }
                }
            }
        }
        Row(Modifier.align(Alignment.CenterEnd).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            if (!simple) {
                if (!mini && cast != null) ChromeButton(ChromeIcon.Remote, "Watch on TV", Palette.text, cast)
                if (!mini && remote != null) ChromeButton(ChromeIcon.Remote, "TV remote", Palette.text, remote)
            }
            if (!mac) DesktopWindowButtons(minimize, maximize, close, barHeight = barHeight, maximized = maximized)
            else Spacer(Modifier.width(12.dp))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).align(Alignment.BottomCenter).background(Color(0xFF1E1E21)))
    }
}

@Composable
internal fun DesktopWindowOnlyTitleBar(mac: Boolean, controls: DesktopWindowControls) =
    DesktopTitleBar(ApplicationState(), mac, {}, {}, {}, controls.minimize, controls.maximize, controls.close, Modifier,
        maximized = controls.maximized, onDoubleClick = controls.doubleClickTitleBar, windowOnly = true)

private val MacTrafficLightsWidth = 70.dp
private val SearchField = Color(0xFF1E1E21)
private val SearchFieldHover = Color.White.copy(alpha = .08f).compositeOver(SearchField)

@Composable
private fun DesktopBrand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        BrandMark(16.dp)
        Text("VIPTV", color = Palette.text, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily(Font(Res.font.bricolage, FontWeight.ExtraBold)))
    }
}

@Composable
private fun ChromeButton(icon: ChromeIcon, label: String, color: Color, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    val keyboardFocus = isKeyboardFocusVisible()
    val focusVisible = focused && keyboardFocus
    val hovered = interaction.pointerHovered()
    val fill by animateColorAsState(if (focusVisible || hovered) Color.White.copy(alpha = if (focusVisible) .16f else .08f) else Color.Transparent,
        responseSpec(), label = "Chrome button fill")
    Box(modifier.size(36.dp).semantics { contentDescription = label }
        .onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, 8.dp, width = 2.dp)
        .background(fill, RoundedCornerShape(8.dp))
        .pointerClickable(interactionSource = interaction, enabled = onClick != null, onClickLabel = label, shape = RoundedCornerShape(8.dp), hover = null) { onClick?.invoke() },
        contentAlignment = Alignment.Center) {
        DesktopChromeIcon(icon, if (onClick == null) color.copy(alpha = color.alpha * .38f) else color, Modifier.size(17.dp))
    }
}

@Composable
private fun TitleBarHit(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    radius: Dp = 8.dp, hover: Color = Color.White.copy(alpha = .08f), content: @Composable () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    val fill by animateColorAsState(if (interactions.pointerHovered()) hover else Color.Transparent, responseSpec(), label = "Title bar fill")
    Box(modifier
        .onFocusChanged { focused = it.isFocused }
        .insetFocusOutline(focused, radius, width = 2.dp)
        .background(fill, RoundedCornerShape(radius))
        .pointerClickable(interactionSource = interactions, indication = null, onClickLabel = label, onClick = onClick, shape = RoundedCornerShape(radius), hover = null),
        contentAlignment = Alignment.Center) { content() }
}
