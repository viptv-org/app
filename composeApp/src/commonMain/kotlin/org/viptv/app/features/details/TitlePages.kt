package org.viptv.app.features.details

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.SaveableStateHolder

private const val TITLE_PAGE = "title:"

private fun titlePageKey(visit: Long) = TITLE_PAGE + visit

@Composable
internal fun SaveableStateHolder.TitlePage(visit: Long, content: @Composable () -> Unit) {
    // SaveableStateProvider alone reuses the last title's nodes, and a menu still closing there crashes the next measure pass.
    key(visit) { SaveableStateProvider(titlePageKey(visit), content) }
}

@Composable
internal fun SaveableStateHolder.ForgetTitlePagesExcept(visits: Set<Long>) {
    LaunchedEffect(this, visits) {
        val kept = visits.map(::titlePageKey)
        keys.filter { it is String && it.startsWith(TITLE_PAGE) && it !in kept }.forEach(::removeState)
    }
}
