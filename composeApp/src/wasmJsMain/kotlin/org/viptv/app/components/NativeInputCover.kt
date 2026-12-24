package org.viptv.app.components

import org.w3c.dom.HTMLElement

// The browser keeps its own focus: Compose losing it leaves a native input focused and its keyboard open.
internal fun HTMLElement.standsBehind(covers: ScreenCovers?) {
    val covered = covers?.covered == true
    if (covered == hasAttribute("inert")) return
    if (!covered) {
        removeAttribute("inert")
        return
    }
    setAttribute("inert", "")
    blur()
    val inputs = querySelectorAll("input")
    for (index in 0 until inputs.length) (inputs.item(index) as? HTMLElement)?.blur()
}
