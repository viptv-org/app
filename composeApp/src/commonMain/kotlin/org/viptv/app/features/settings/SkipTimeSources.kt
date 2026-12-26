package org.viptv.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.viptv.app.theme.Palette

internal const val SKIP_TIME_SOURCE_LICENCE = "AniSkip data is available under the ODbL 1.0."
internal const val ODBL_URL = "https://opendatacommons.org/licenses/odbl/1-0/"

internal data class SkipTimeSource(val name: String, val url: String)

internal val skipTimeSources = listOf(
    SkipTimeSource("AniSkip", "https://aniskip.com"),
    SkipTimeSource("Anime Skip", "https://anime-skip.com"),
    SkipTimeSource("TheIntroDB", "https://theintrodb.org"),
)

private fun skipTimeSourceNames(): String = if (skipTimeSources.size == 1) skipTimeSources.single().name
else skipTimeSources.dropLast(1).joinToString(", ") { it.name } + " and " + skipTimeSources.last().name

internal fun skipTimeSourceLine(): String = "Skip times from ${skipTimeSourceNames()}."

private fun linkStyles() = TextLinkStyles(style = SpanStyle(color = Palette.secondary, textDecoration = TextDecoration.Underline))

private fun linkListener(onOpen: (String) -> Unit) = object : LinkInteractionListener {
    override fun onClick(link: LinkAnnotation) {
        val url = (link as? LinkAnnotation.Url)?.url ?: return
        onOpen(url)
    }
}

internal fun skipTimeSourceText(onOpen: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    append("Skip times from ")
    skipTimeSources.forEachIndexed { index, source ->
        if (index > 0) append(if (index == skipTimeSources.lastIndex) " and " else ", ")
        pushLink(LinkAnnotation.Url(source.url, linkStyles(), linkListener(onOpen)))
        append(source.name)
        pop()
    }
    append(".")
}

internal fun skipTimeSourceLicenceText(onOpen: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    append("AniSkip data is available under the ")
    pushLink(LinkAnnotation.Url(ODBL_URL, linkStyles(), linkListener(onOpen)))
    append("ODbL 1.0")
    pop()
    append(".")
}

@Composable
internal fun SkipTimeSources(television: Boolean = false, scale: Float = 1f) {
    if (television) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp * scale)) {
            Text(skipTimeSourceLine(), color = Palette.tertiary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)
            Text(SKIP_TIME_SOURCE_LICENCE, color = Palette.tertiary, fontSize = (22 * scale).sp, lineHeight = (32 * scale).sp)
        }
        return
    }
    val uriHandler = LocalUriHandler.current
    val open: (String) -> Unit = remember(uriHandler) { { url -> runCatching { uriHandler.openUri(url) } } }
    val sources = remember(open) { skipTimeSourceText(open) }
    val licence = remember(open) { skipTimeSourceLicenceText(open) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(sources, color = Palette.tertiary)
        Text(licence, color = Palette.tertiary)
    }
}
