package org.viptv.app.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource

@UnstableApi
internal fun media3HttpDataSourceFactory(headers: Map<String, String> = emptyMap(), readTimeoutMs: Int? = null): DefaultHttpDataSource.Factory =
    DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setDefaultRequestProperties(headers)
        .apply { if (readTimeoutMs != null) setReadTimeoutMs(readTimeoutMs) }

@UnstableApi
internal fun media3DataSourceFactory(context: Context, headers: Map<String, String> = emptyMap(), readTimeoutMs: Int? = null): DataSource.Factory =
    DefaultDataSource.Factory(context, media3HttpDataSourceFactory(headers, readTimeoutMs))
