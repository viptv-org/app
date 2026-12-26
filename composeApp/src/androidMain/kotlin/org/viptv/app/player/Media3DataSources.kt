package org.viptv.app.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicLong

@UnstableApi
internal fun media3HttpDataSourceFactory(headers: Map<String, String> = emptyMap(), readTimeoutMs: Int? = null): DefaultHttpDataSource.Factory =
    DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setDefaultRequestProperties(headers)
        .apply { if (readTimeoutMs != null) setReadTimeoutMs(readTimeoutMs) }

@UnstableApi
internal fun media3DataSourceFactory(context: Context, headers: Map<String, String> = emptyMap(), readTimeoutMs: Int? = null,
    transfers: TransferListener? = null): DataSource.Factory =
    DefaultDataSource.Factory(context, media3HttpDataSourceFactory(headers, readTimeoutMs)).setTransferListener(transfers)

@UnstableApi
internal class LoadedBytes : TransferListener {
    private val total = AtomicLong()
    val value: Long get() = total.get()
    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) { total.addAndGet(bytesTransferred.toLong()) }
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
}
