package org.viptv.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.viptv.app.features.sources.BrowserSourceDrawer
import org.viptv.app.features.sources.SourcesScreen
import org.viptv.app.state.ApplicationState
import org.viptv.app.state.downloadedSourceItems
import org.viptv.app.state.failedSources
import org.viptv.app.state.sourceListKey
import org.viptv.engine.wire.SourceCandidate

@Composable
internal fun PlayerSourcePicker(state: ApplicationState, television: Boolean, tablet: Boolean, browser: Boolean,
    choose: (SourceCandidate) -> Unit, close: () -> Unit, retry: () -> Unit, manageAddons: () -> Unit = {},
    configureSource: (String) -> Unit = {}, openGateways: (() -> Unit)? = null) {
    val downloaded = remember(state.downloadedSources, state.downloads) { state.downloadedSourceItems() }
    val drawer = @Composable {
        SourcesScreen(state.sourceTitle, state.sources, busy = false, state.error, choose, close, state.detail, television, tablet,
            loadingMore = state.findingSources, selectedSource = state.playingSource?.sourceListKey(), torrentOnlyProviders = state.torrentOnlySources,
            groups = state.sourceGroups, errorCode = state.errorCode, openGateways = openGateways, producers = state.sourceProducers,
            failed = state.failedSources(), retry = retry, manageAddons = manageAddons, configureSource = configureSource,
            openFailure = state.openFailure, playingSource = state.playingSource?.sourceListKey(), downloadedSources = downloaded)
    }
    if (browser && !television) BrowserSourceDrawer(close, isPage = false, drawer) else drawer()
}
