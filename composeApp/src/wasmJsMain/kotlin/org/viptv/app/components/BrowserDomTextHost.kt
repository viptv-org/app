package org.viptv.app.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.viewinterop.HtmlElementView
import kotlinx.browser.document
import org.w3c.dom.HTMLInputElement
import org.viptv.app.resources.Res
import org.viptv.app.theme.Palette
import kotlin.math.roundToInt

internal val LocalDomFormId = staticCompositionLocalOf<String?> { null }

private var domTextReady = false

private fun ensureDomText() {
    if (domTextReady) return
    domTextReady = true
    installDomTextStyle()
    listOf("400", "500", "600", "700").forEach { weight ->
        registerDomFont("Onest", Res.getUri("font/onest_$weight.ttf"), weight)
    }
}

private fun Color.css() = "rgba(${(red * 255).roundToInt()},${(green * 255).roundToInt()},${(blue * 255).roundToInt()},$alpha)"

private fun inputMode(type: KeyboardType): String? = when (type) {
    KeyboardType.Number, KeyboardType.NumberPassword -> "numeric"
    KeyboardType.Decimal -> "decimal"
    KeyboardType.Phone -> "tel"
    KeyboardType.Email -> "email"
    KeyboardType.Uri -> "url"
    else -> null
}

private fun HTMLInputElement.show(spec: DomTextSpec, fontPx: Float, formId: String?) {
    bindFormInput(this, formId, spec.name, spec.enterKeyHint)
    type = if (spec.secret) "password" else "text"
    setAttribute("autocomplete", spec.autocomplete)
    inputMode(spec.keyboardType)?.let { setAttribute("inputmode", it) } ?: removeAttribute("inputmode")
    setAttribute("aria-label", spec.label)
    placeholder = spec.placeholder.orEmpty()
    disabled = !spec.enabled
    style.opacity = if (spec.enabled) "1" else "0.5"
    paintDomInput(this, spec.textColor.css(), spec.fill.takeOrElse { Color.Transparent }.compositeOver(Palette.background).css())
    style.fontSize = "${fontPx}px"
    // Never reset the native caret or composition when mirroring its own input event.
    if (value != spec.value) value = spec.value
}

internal object BrowserDomTextHost : DomTextHost {
    @Composable
    override fun Field(spec: DomTextSpec, modifier: Modifier, decoration: @Composable (input: @Composable (Modifier) -> Unit) -> Unit) {
        val latest by rememberUpdatedState(spec)
        val formId = LocalDomFormId.current
        val density = LocalDensity.current
        val fontPx = with(density) { spec.fontSize.toDp().value }
        val lineHeight = with(density) { (spec.fontSize.toDp() * 1.5f) }
        val focus = remember { mutableListOf<FocusInteraction.Focus>() }
        val composeFocus = remember { MutableInteractionSource() }
        val composeFocused by composeFocus.collectIsFocusedAsState()
        var inputElement by remember { mutableStateOf<HTMLInputElement?>(null) }
        LaunchedEffect(composeFocused) {
            if (composeFocused) inputElement?.focus()
        }
        Box(modifier.focusable(interactionSource = composeFocus)) {
            decoration { inputModifier ->
                HtmlElementView(factory = {
                    ensureDomText()
                    (document.createElement("input") as HTMLInputElement).apply {
                        className = "viptv-dom-text"
                        setAttribute("autocapitalize", "off")
                        setAttribute("autocorrect", "off")
                        setAttribute("spellcheck", "false")
                        style.cssText = "box-sizing:border-box;width:100%;height:100%;margin:0;padding:0;border:none;outline:none;" +
                            "background:transparent;"
                        oninput = { latest.onValueChange(value); null }
                        onkeydown = { event ->
                            val enter = latest.onEnter
                            if (event.key == "Enter" && !event.isComposing && enter != null) {
                                event.preventDefault(); enter()
                            } else if (event.key == "Escape" && latest.onEscape != null) {
                                event.preventDefault(); event.stopPropagation(); latest.onEscape?.invoke()
                            }
                            null
                        }
                        onfocus = {
                            val entered = FocusInteraction.Focus()
                            focus += entered
                            latest.interactionSource?.tryEmit(entered)
                            null
                        }
                        onblur = {
                            focus.removeFirstOrNull()?.let { latest.interactionSource?.tryEmit(FocusInteraction.Unfocus(it)) }
                            null
                        }
                    }.also { inputElement = it }
                }, modifier = inputModifier.nativeFormSlot(lineHeight), update = { input ->
                    input.show(spec, fontPx, formId)
                }, onRelease = { input ->
                    input.oninput = null; input.onkeydown = null; input.onfocus = null; input.onblur = null
                    if (inputElement == input) inputElement = null
                })
            }
        }
    }
}