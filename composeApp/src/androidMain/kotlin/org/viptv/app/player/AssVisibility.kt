package org.viptv.app.player

internal data class AssCleaned(val text: String, val dropped: Int)

// Decides which Dialogue events a libass renderer would actually show, for renderers that ignore override tags.
internal class AssVisibility(script: String, eventFormat: String? = null) {
    private val playResX: Double
    private val playResY: Double
    private val styles = mutableMapOf<String, AssLook>()
    private var format: List<String>? = eventFormat?.let(::formatFields)

    init {
        var section = ""
        var x: Double? = null
        var y: Double? = null
        var styleFormat: List<String>? = null
        script.lineSequence().forEach { raw ->
            val line = raw.trim().trimStart('﻿')
            if (line.startsWith("[")) { section = line.lowercase(); return@forEach }
            val colon = line.indexOf(':').takeIf { it > 0 } ?: return@forEach
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when {
                section == "[script info]" && key == "playresx" -> x = value.toDoubleOrNull()
                section == "[script info]" && key == "playresy" -> y = value.toDoubleOrNull()
                section.endsWith("styles]") && key == "format" -> styleFormat = formatFields(value)
                section.endsWith("styles]") && key == "style" -> styleFormat?.let { fields -> AssLook.style(fields, value)?.let { styles[it.first] = it.second } }
                section == "[events]" && key == "format" && format == null -> format = formatFields(value)
            }
        }
        val width = x?.takeIf { it > 0 }
        val height = y?.takeIf { it > 0 }
        playResX = width ?: height?.let { if (it == 1024.0) 1280.0 else it * 4 / 3 } ?: 384.0
        playResY = height ?: width?.let { if (it == 1280.0) 1024.0 else it * 3 / 4 } ?: 288.0
    }

    fun clean(text: String): AssCleaned {
        val local = if (text.contains("[Events]", ignoreCase = true) || text.contains("[Script Info]", ignoreCase = true)) AssVisibility(text) else this
        var dropped = 0
        val kept = text.split('\n').filter { line ->
            val body = line.trimStart('﻿', ' ', '\t')
            if (!body.startsWith("Dialogue:", ignoreCase = true)) return@filter true
            local.visible(body.substringAfter(':').trimEnd('\r')).also { if (!it) dropped++ }
        }
        return AssCleaned(if (dropped == 0) text else kept.joinToString("\n"), dropped)
    }

    fun visible(fields: String): Boolean {
        val names = format ?: DefaultEventFormat
        val values = fields.split(',', limit = names.size)
        if (values.size < names.size) return true
        val styleName = names.indexOf("style").takeIf { it >= 0 }?.let { values[it].trim().trimStart('*') }
        val base = styleName?.let(styles::get) ?: styles["Default"] ?: AssLook()
        val text = names.indexOf("text").takeIf { it >= 0 }?.let(values::get) ?: return true
        return visibleText(text, base)
    }

    private fun visibleText(text: String, base: AssLook): Boolean {
        var look = base
        var drawing = false
        var shown = false
        var index = 0
        while (index < text.length) {
            if (text[index] == '{') {
                val end = text.indexOf('}', index).takeIf { it > 0 } ?: text.length
                for ((name, argument) in overrideTags(text.substring(index + 1, end))) {
                    when (name) {
                        "t" -> if (AnimatedVisibility.any { argument.contains("\\$it") }) return true
                        "r" -> look = styles[argument.trim()] ?: base
                        "p" -> drawing = (argument.trim().toIntOrNull() ?: 0) > 0
                        "alpha", "1a" -> look = look.copy(fillAlpha = assAlpha(argument) ?: base.fillAlpha)
                        "fs" -> if (argument.isEmpty() || argument[0] != '+' && argument[0] != '-')
                            look = look.copy(size = argument.toDoubleOrNull()?.takeIf { it > 0 } ?: base.size)
                        "fscx" -> look = look.copy(scaleX = argument.toDoubleOrNull() ?: base.scaleX)
                        "fscy" -> look = look.copy(scaleY = argument.toDoubleOrNull() ?: base.scaleY)
                        "pos" -> numbers(argument).takeIf { it.size == 2 }?.let { if (outside(it[0], it[1])) return false }
                        "move" -> numbers(argument).takeIf { it.size >= 4 }?.let { if (outside(it[0], it[1]) && outside(it[2], it[3])) return false }
                        "clip" -> numbers(argument).takeIf { it.size == 4 }?.let { (x1, y1, x2, y2) ->
                            if (x2 <= x1 || y2 <= y1 || x2 <= 0 || y2 <= 0 || x1 >= playResX || y1 >= playResY) return false
                        }
                    }
                }
                index = end + 1
                continue
            }
            val next = text.indexOf('{', index).takeIf { it >= 0 } ?: text.length
            val words = text.substring(index, next).replace("\\N", "").replace("\\n", "").replace("\\h", "")
            if (!drawing && words.isNotBlank() && look.visible) shown = true
            index = next
        }
        return shown
    }

    private fun outside(x: Double, y: Double) = x < 0 || y < 0 || x > playResX || y > playResY

    private companion object {
        val DefaultEventFormat = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        val TagNames = listOf("alpha", "fscx", "fscy", "fsp", "fs", "pos", "move", "iclip", "clip", "pbo", "p", "1a", "2a", "3a", "4a", "t", "r")
        val AnimatedVisibility = listOf("alpha", "1a", "fs", "clip")

        fun formatFields(value: String) = value.substringAfter(':', value).split(',').map { it.trim().lowercase() }

        fun numbers(argument: String) = argument.trim().removePrefix("(").removeSuffix(")").split(',').mapNotNull { it.trim().toDoubleOrNull() }

        fun overrideTags(block: String): List<Pair<String, String>> {
            val tags = mutableListOf<Pair<String, String>>()
            var index = block.indexOf('\\')
            while (index >= 0 && index < block.length) {
                var end = index + 1
                var depth = 0
                while (end < block.length && (depth > 0 || block[end] != '\\')) {
                    if (block[end] == '(') depth++ else if (block[end] == ')') depth--
                    end++
                }
                val tag = block.substring(index + 1, end)
                TagNames.firstOrNull { tag.startsWith(it, ignoreCase = true) }?.let { name ->
                    val argument = tag.substring(name.length)
                    if (name == "r" || argument.isEmpty() || argument[0] == '(' || argument[0] == '&' || argument[0] == '-' || argument[0] == '.' ||
                        argument[0].isDigit() || argument[0].isWhitespace()) tags += name to argument.trim().removePrefix("(").removeSuffix(")")
                }
                index = end
            }
            return tags
        }
    }
}

internal data class AssLook(val fillAlpha: Int = 0, val size: Double = 20.0, val scaleX: Double = 100.0, val scaleY: Double = 100.0) {
    val visible get() = fillAlpha < 0xFF && size > 0 && scaleX > 0 && scaleY > 0

    companion object {
        fun style(fields: List<String>, value: String): Pair<String, AssLook>? {
            val values = value.split(',', limit = fields.size).map { it.trim() }
            if (values.size < fields.size) return null
            fun field(name: String) = fields.indexOf(name).takeIf { it >= 0 }?.let(values::get)
            val name = field("name") ?: return null
            return name to AssLook(field("primarycolour")?.let(::assColourAlpha) ?: 0,
                field("fontsize")?.toDoubleOrNull() ?: 20.0, field("scalex")?.toDoubleOrNull() ?: 100.0, field("scaley")?.toDoubleOrNull() ?: 100.0)
        }
    }
}

internal fun assAlpha(argument: String): Int? = argument.trim().removePrefix("&").removePrefix("H").removePrefix("h").removeSuffix("&")
    .takeIf { it.isNotEmpty() }?.toIntOrNull(16)?.coerceIn(0, 0xFF)

private fun assColourAlpha(value: String): Int? {
    val number = if (value.startsWith("&H", ignoreCase = true)) value.substring(2).trimEnd('&').toLongOrNull(16) else value.toLongOrNull()
    return number?.let { ((it shr 24) and 0xFF).toInt() }
}
