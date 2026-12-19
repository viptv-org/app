package org.viptv.app

import java.io.File
import kotlin.test.*

class TvLongNamesScanTest {
    private val root = File("src/commonMain/kotlin/org/viptv/app")
    private val sharedTvFiles = setOf("features/live/LiveGuideCells.kt", "features/live/LivePreview.kt", "features/home/MediaCard.kt")

    private val stillTruncating = mapOf(
        "components/TvTextField.kt: placeholder" to "a hint inside an empty field, not a name",
        "features/home/MediaCard.kt: chip" to "a short badge on the art",
        "features/live/LivePreview.kt: listOfNotNull(channel.number, channel.name).joinToString(\" · \")" to "the phone preview line; the TV panel's line reads in full",
        "features/live/LivePreview.kt: timeLine" to "the phone panel's time line; the TV panel's line reads in full",
        "features/remote/TvDevicePicker.kt: device.name" to "remote device row, pending conversion",
        "features/remote/TvDevicePicker.kt: if (offline) \"Offline\" else device.model ?: device.origin.removePrefix(\"https://\").substringBefore(\":\")" to "remote device row, pending conversion",
        "features/remote/TvDevicePicker.kt: value" to "remote device row, pending conversion",
        "features/remote/TvRemoteSheet.kt: tv.name" to "remote sheet heading, pending conversion",
        "features/calendar/TvCalendarPreview.kt: action?.label ?: \"View details\"" to "a fixed action label",
        "features/home/TvCatalogCard.kt: label" to "a short status badge on the art",
        "features/entry/TvSignInChoice.kt: title" to "entry choice title, pending conversion",
        "features/entry/TvSignInChoice.kt: it" to "entry choice detail, pending conversion",
        "features/history/TvHistoryScreen.kt: target?.entry?.card?.title?.let { \"“\$it”\" }.orEmpty()" to "history dialog title, pending conversion",
        "features/history/TvHistoryScreen.kt: card.title" to "history row title, pending conversion",
        "features/history/TvHistoryScreen.kt: entry.watchStateLine()" to "history row detail, pending conversion",
        "features/history/TvHistoryScreen.kt: note" to "history row note, pending conversion",
        "features/live/TvLiveOrganizeScreen.kt: detail" to "organize row detail, pending conversion",
        "features/live/TvLiveOrganizeScreen.kt: listOfNotNull(\"\${preset.channelCount} ch · \${preset.categoryCount} categories\", summary).joinToString(\" — \")" to "organize preset line, pending conversion",
        "features/live/TvLiveOrganizeScreen.kt: \"\${sample.channelName} → \$streams\"" to "organize sample line, pending conversion",
        "features/live/TvLiveOrganizeScreen.kt: item.displayName" to "organize item name, pending conversion",
        "features/live/TvLiveOrganizeScreen.kt: label" to "organize row label, pending conversion",
        "features/settings/TvAccountDevices.kt: device.displayName()" to "settings row, pending conversion",
        "features/settings/TvAccountDevices.kt: device.platformLine()" to "settings row, pending conversion",
        "features/settings/TvAccountDevices.kt: device.activityLine(now, clock24).joinToString(\" · \")" to "settings row, pending conversion",
        "features/settings/TvAddonInstall.kt: name" to "settings row, pending conversion",
        "features/settings/TvAddonSettings.kt: info[addon.id]?.subtitle ?: if (!addon.enabled) \"Disabled for this account\" else addon.providesSummary()" to "settings row, pending conversion",
        "features/settings/TvGatewaySettings.kt: \"Checking…\"" to "a fixed status label",
        "features/settings/TvGatewaySettings.kt: checked?.let(::capacityLabel) ?: \"Check capacity\"" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrationForm.kt: provider.label" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrationForm.kt: schema.name" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrationForm.kt: sourceIntegrationRole(schema.plugin_id)" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrationForm.kt: sourceIntegrationDetail(schema)" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrations.kt: connection.name" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrations.kt: xtreamStatusLabel(connection) + \" · \" + xtreamScopeSummary(connection.scopes)" to "settings row, pending conversion",
        "features/settings/TvSourceIntegrations.kt: it" to "settings row, pending conversion",
        "features/settings/TvVodMatchesSettings.kt: row.name" to "settings row, pending conversion",
        "features/settings/TvVodMatchesSettings.kt: listOfNotNull(state.providerName(row.providerId), vodMatchTypeLabel(row.type), row.year?.toString()).joinToString(\" · \")" to "settings row, pending conversion",
        "features/settings/TvVodMatchesSettings.kt: row.metadataId?.let { \"Matched · \$it\" } ?: \"No metadata match\"" to "settings row, pending conversion",
        "features/settings/TvVodMatchesSettings.kt: if (form.metadataId.isBlank()) \"Match title\" else \"Edit match\"" to "a fixed heading",
        "features/settings/TvVodMatchesSettings.kt: form.name" to "settings form name, pending conversion",
        "features/settings/TvXtreamConnections.kt: connection.name" to "settings row, pending conversion",
        "features/settings/TvXtreamConnections.kt: xtreamStatusLine(connection) + \" · \" + xtreamScopeSummary(connection.scopes)" to "settings row, pending conversion",
        "features/settings/TvXtreamConnections.kt: if (creating) \"Add an Xtream connection\" else requireNotNull(connection).name" to "settings form heading, pending conversion",
    )

    private val textCall = Regex("""(?<![\w.])(Text|BasicText|ClampedText)\(""")
    private val oneLine = Regex("""\bmaxLines\s*=\s*1\b""")

    private fun path(file: File) = file.relativeTo(root).invariantSeparatorsPath

    private fun tvSources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .filter { it.name.startsWith("Tv") || path(it) in sharedTvFiles }.toList()

    private fun arguments(source: String, open: Int): String {
        var depth = 0
        var quoted = false
        var index = open
        while (index < source.length) {
            val char = source[index]
            when {
                quoted && char == '\\' -> index++
                char == '"' -> quoted = !quoted
                !quoted && char == '(' -> depth++
                !quoted && char == ')' -> if (--depth == 0) return source.substring(open + 1, index)
            }
            index++
        }
        return source.substring(open + 1)
    }

    private fun firstArgument(arguments: String): String {
        var depth = 0
        var quoted = false
        for ((index, char) in arguments.withIndex()) {
            when {
                char == '"' && (index == 0 || arguments[index - 1] != '\\') -> quoted = !quoted
                !quoted && char in "([{" -> depth++
                !quoted && char in ")]}" -> depth--
                !quoted && depth == 0 && char == ',' -> return arguments.substring(0, index).trim()
            }
        }
        return arguments.trim()
    }

    private fun truncatingTexts(): List<String> = tvSources().flatMap { file ->
        val source = file.readText()
        textCall.findAll(source).mapNotNull { call ->
            val arguments = arguments(source, call.range.last)
            val ellipsizes = call.groupValues[1] == "ClampedText" || arguments.contains("TextOverflow.Ellipsis")
            if (!oneLine.containsMatchIn(arguments) || !ellipsizes || arguments.contains("readsInFull(")) null
            else "${path(file)}: ${firstArgument(arguments).replace(Regex("""\s+"""), " ").take(120)}"
        }.toList()
    }.distinct()

    @Test fun everySingleLineTvNameReadsInFullOnFocus() {
        assertTrue(root.isDirectory, "run from the composeApp module: ${root.absolutePath}")
        val found = truncatingTexts().toSet()
        assertEquals(emptySet(), found - stillTruncating.keys,
            "a single-line TV text that ellipsizes adds Modifier.readsInFull(focused), or the allowlist says why it can't")
        assertEquals(emptySet(), stillTruncating.keys - found, "stale allowlist entries")
    }

    @Test fun theScanSeesTruncatingTexts() {
        assertTrue(truncatingTexts().size >= stillTruncating.size, "the scan must find the allowlisted texts")
        val clean = File(root, "features/live/TvChannelBanner.kt").readText()
        assertTrue(textCall.findAll(clean).count { oneLine.containsMatchIn(arguments(clean, it.range.last)) && arguments(clean, it.range.last).contains("readsInFull(") } >= 4,
            "the channel banner's names read in full")
    }
}
