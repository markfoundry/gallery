package com.markfoundry.gallery.vault.android

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.markfoundry.gallery.vault.VaultStore
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Plays a vault video in ExoPlayer straight from the encrypted file: seeks decrypt only the 1 MiB segments
 * they touch, and nothing is written in plain form. Use `vault://<uuid>` as the media URI with
 * `ProgressiveMediaSource.Factory(VaultDataSource.Factory { store })`.
 */
@OptIn(UnstableApi::class)
class VaultDataSource(private val store: () -> VaultStore?) : BaseDataSource(false) {
    private var channel: SeekableByteChannel? = null
    private var uri: Uri? = null
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uuid = dataSpec.uri.host ?: throw IOException("not a vault uri")
        val s = store()?.takeIf { it.isOpen } ?: throw IOException("vault is locked")
        val ch = s.openMediaSeekable(uuid)
        ch.position(dataSpec.position)
        channel = ch
        uri = dataSpec.uri
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else ch.size() - dataSpec.position
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val ch = channel ?: throw IOException("not open")
        val n = ch.read(ByteBuffer.wrap(buffer, offset, minOf(length.toLong(), remaining).toInt()))
        if (n < 0) return C.RESULT_END_OF_INPUT
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        val ch = channel ?: return
        channel = null
        try {
            ch.close()
        } finally {
            transferEnded()
        }
    }

    class Factory(private val store: () -> VaultStore?) : DataSource.Factory {
        override fun createDataSource(): DataSource = VaultDataSource(store)
    }

    companion object {
        fun uriFor(uuid: String): Uri = Uri.parse("vault://$uuid")
    }
}
