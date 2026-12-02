package org.viptv.app.player

internal class AssSplit(val fixed: ByteArray?, val lifted: ByteArray?)

internal class AssPlacement(script: String, eventFormat: String? = null) {
    private val bottom = mutableMapOf<String, Boolean>()
    private var format: List<String>? = eventFormat?.let(::formatFields)

    init {
        var section = ""
        var styleFormat: List<String>? = null
        script.lineSequence().forEach { raw ->
            val line = raw.trim().trimStart('﻿')
            if (line.startsWith("[")) { section = line.lowercase(); return@forEach }
            val colon = line.indexOf(':').takeIf { it > 0 } ?: return@forEach
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            when {
                section.endsWith("styles]") && key == "format" -> styleFormat = formatFields(value)
                section.endsWith("styles]") && key == "style" -> styleFormat?.let { fields ->
                    val values = value.split(',', limit = fields.size).map { it.trim() }
                    val name = fields.indexOf("name").takeIf { it >= 0 && values.size == fields.size }?.let(values::get) ?: return@let
                    val alignment = values[fields.indexOf("alignment").takeIf { it >= 0 } ?: return@let].toIntOrNull() ?: return@let
                    bottom[name.trimStart('*')] = alignment in 1..3
                }
                section == "[events]" && key == "format" && format == null -> format = formatFields(value)
            }
        }
    }

    fun lifts(fields: String): Boolean {
        val names = format ?: DefaultEventFormat
        val values = fields.split(',', limit = names.size)
        if (values.size < names.size) return false
        fun field(name: String) = names.indexOf(name).takeIf { it >= 0 }?.let(values::get)
        val effect = field("effect")?.trim()?.lowercase().orEmpty()
        if (effect.startsWith("banner") || effect.startsWith("scroll")) return false
        val style = field("style")?.trim()?.trimStart('*')
        val styleBottom = style?.let(bottom::get) ?: bottom["Default"] ?: true
        return liftsText(field("text") ?: return false, styleBottom)
    }

    fun split(script: ByteArray): AssSplit {
        val fixed = java.io.ByteArrayOutputStream(script.size)
        val lifted = java.io.ByteArrayOutputStream(script.size)
        var fixedEvents = false
        var liftedEvents = false
        var start = 0
        while (start < script.size) {
            val newline = script.indexOf('\n'.code.toByte(), start)
            val end = if (newline < 0) script.size else newline + 1
            val body = script.decodeToString(start, end).trimStart('﻿', ' ', '\t')
            val target = when {
                !body.startsWith("Dialogue:", ignoreCase = true) -> null
                lifts(body.substringAfter(':').trimStart().trimEnd('\n', '\r')) -> lifted.also { liftedEvents = true }
                else -> fixed.also { fixedEvents = true }
            }
            if (target == null) { fixed.write(script, start, end - start); lifted.write(script, start, end - start) }
            else target.write(script, start, end - start)
            start = end
        }
        return AssSplit(fixed.toByteArray().takeIf { fixedEvents }, lifted.toByteArray().takeIf { liftedEvents })
    }

    private fun ByteArray.indexOf(value: Byte, from: Int): Int {
        for (index in from until size) if (this[index] == value) return index
        return -1
    }

    private fun liftsText(text: String, styleBottom: Boolean): Boolean {
        var aligned: Boolean? = null
        var index = text.indexOf('{')
        while (index >= 0) {
            val end = text.indexOf('}', index).takeIf { it > 0 } ?: text.length
            for (tag in text.substring(index + 1, end).split('\\').drop(1)) {
                val name = tag.trim().lowercase()
                when {
                    name.startsWith("pos(") || name.startsWith("move(") -> return false
                    aligned == null -> alignment(name)?.let { aligned = it in 1..3 }
                }
            }
            index = text.indexOf('{', end)
        }
        return aligned ?: styleBottom
    }

    private companion object {
        val DefaultEventFormat = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")

        fun formatFields(value: String) = value.substringAfter(':', value).split(',').map { it.trim().lowercase() }

        fun alignment(tag: String): Int? {
            val digits = when {
                tag.startsWith("an") -> tag.substring(2)
                tag.startsWith("a") -> tag.substring(1)
                else -> return null
            }
            return digits.takeIf { it.firstOrNull()?.isDigit() == true }?.takeWhile(Char::isDigit)?.toIntOrNull()
        }
    }
}
