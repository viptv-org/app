package org.viptv.app.flow

import org.viptv.app.components.InputSurface

internal data class SkinSurface(
    val name: String,
    val input: InputSurface,
    val width: Int,
    val height: Int,
    val density: Float = 1f,
    val tablet: Boolean = false,
) {
    val television: Boolean get() = input == InputSurface.Television
    val pointer: Boolean get() = input == InputSurface.Browser || input == InputSurface.Desktop
    val phone: Boolean get() = input == InputSurface.Touch && !tablet
}

internal object SurfaceMatrix {
    val player: List<SkinSurface> = listOf(
        SkinSurface("Television", InputSurface.Television, 1920, 1080, density = 2f),
        SkinSurface("Touch phone", InputSurface.Touch, 390, 844),
        SkinSurface("Touch tablet", InputSurface.Touch, 1024, 768, tablet = true),
        SkinSurface("Desktop", InputSurface.Desktop, 1280, 720),
        SkinSurface("Browser", InputSurface.Browser, 1440, 900),
    )
}
