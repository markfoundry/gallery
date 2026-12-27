package com.markfoundry.gallery.ui.components

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.LocalUris
import java.io.IOException

/**
 * What the video and audio players read from: files on this phone and nothing else. ExoPlayer's default source also knows
 * `http`, `https`, `udp` and `rtmp`; the app has the internet permission only for model downloads and the cloud backup (net/), so the players
 * get a source that has no such branch at all, and refuses any other address before anything is opened. The vault player
 * has its own (`vault://`). A test scans that no player is built with the default source.
 */
object LocalOnlyPlayback {
    @androidx.annotation.OptIn(UnstableApi::class)
    fun mediaSourceFactory(context: Context): MediaSource.Factory = DefaultMediaSourceFactory(DataSource.Factory { LocalOnlyDataSource(context.applicationContext) })
}

@androidx.annotation.OptIn(UnstableApi::class)
private class LocalOnlyDataSource(private val context: Context) : DataSource {
    private val listeners = ArrayList<TransferListener>()
    private var source: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
        source?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme
        if (!LocalUris.isLocal(scheme)) throw IOException("${AppInfo.NAME} plays files on this phone only (not $scheme)")
        val next: DataSource = if (scheme == "content") ContentDataSource(context) else FileDataSource()
        listeners.forEach(next::addTransferListener)
        source = next
        return next.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = source?.read(buffer, offset, length) ?: throw IOException("not open")

    override fun getUri(): Uri? = source?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            source?.close()
        } finally {
            source = null
        }
    }
}
