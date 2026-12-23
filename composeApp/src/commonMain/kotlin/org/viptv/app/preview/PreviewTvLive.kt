package org.viptv.app.preview

import org.viptv.app.features.live.LiveChannel
import org.viptv.app.features.live.LiveProgram
import org.viptv.app.resources.Res
import org.viptv.engine.wire.Card
import org.viptv.engine.wire.MediaIdentity

internal object PreviewTvLive {
    private val newsFrame = Res.getUri("files/ui-preview/tv-live.jpg")
    val categories = listOf("News", "Sports", "Movies", "Kids", "Music")
    val referenceNames = listOf("PK | HUM EUROPE HD", "PK | ARY DIGITAL SD", "PK | ARY DIGITAL HD", "PK | ARY DIGITAL 4K", "PK | GREEN TV HD")
    private val reference = referenceNames.mapIndexed { index, name ->
        val programs = if (index % 2 == 1) emptyList() else listOf(
            LiveProgram("ref-$index-0", "[Drama Serial]", PreviewLive.start - 30, PreviewLive.start + 60),
            LiveProgram("ref-$index-1", "[Morning Show]", PreviewLive.start + 60, PreviewLive.start + 150),
        )
        LiveChannel(Card(identity = MediaIdentity("live-ref-$index", "channel", emptyList()), provider_id = "preview", title = name, badges = emptyList()),
            number = "${130 + index}", category = "PAK | ENTERTAINMENT HD", programs = programs, qualityLabel = name.substringAfterLast(' '))
    }
    val channels = PreviewLive.channels.mapIndexed { index, channel ->
        if (index == 0) channel.copy(card = channel.card.copy(landscape = newsFrame, badges = listOf("HD", "CC")),
            programs = channel.programs.map { it.copy(artwork = newsFrame) }) else channel
    }.let { listOf(it.first()) + reference + it.drop(1) }
}
