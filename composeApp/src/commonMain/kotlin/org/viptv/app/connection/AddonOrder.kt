package org.viptv.app.connection

import org.viptv.engine.wire.IntegrationConnection

internal fun withAddonOrder(installed: List<IntegrationConnection>, orderedAddonIds: List<String>): List<String> {
    val addonIds = installed.filter { it.plugin_id == "stremio" }.map { it.id }
    if (addonIds.sorted() != orderedAddonIds.sorted()) throw LocalFailure("The add-on list changed. Try again.")
    val next = orderedAddonIds.iterator()
    return installed.map { if (it.plugin_id == "stremio") next.next() else it.id }
}
