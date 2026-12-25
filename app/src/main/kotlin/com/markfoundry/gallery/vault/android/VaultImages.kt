package com.markfoundry.gallery.vault.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.gallery.vault.VaultStore
import com.markfoundry.gallery.vault.sampleSizeFor
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A vault image for Coil: the item's thumbnail, or the full picture for the viewer, at about [sizePx]. */
data class VaultImage(val sessionId: String, val uuid: String, val full: Boolean, val sizePx: Int)

/**
 * Decrypts into memory and decodes from memory; nothing is written to any cache folder. The result is an
 * [ImageFetchResult] (a decoded bitmap), so no Coil decoder runs and no temporary file is created. Requests
 * turn the disk cache off, and memory-cache keys carry the unlock session, so [purge] on lock (and a new
 * session after unlock) means a locked vault's bitmaps are never shown again.
 *
 * An item without a stored thumbnail (one added from an export file that had none) gets one made in memory
 * from the item itself: the photo decoded small, or a video's first frame read through the decrypting channel.
 */
class VaultImageFetcher(
    private val data: VaultImage,
    private val store: () -> VaultStore?,
) : Fetcher {
    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        val s = store()?.takeIf { it.isOpen && it.sessionId == data.sessionId } ?: return@withContext null
        val bitmap = try {
            when {
                data.full -> decode(s.openMedia(data.uuid).use { it.readBytes() }, data.sizePx)
                else -> s.readThumb(data.uuid)?.let { decode(it, data.sizePx) } ?: madeThumb(s)
            }
        } catch (_: Exception) {
            null
        } ?: return@withContext null
        ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.MEMORY)
    }

    private fun madeThumb(s: VaultStore): Bitmap? {
        val item = s.item(data.uuid) ?: return null
        return if (item.isVideo) videoFrame(s, data.sizePx) else decode(s.openMedia(data.uuid).use { it.readBytes() }, data.sizePx)
    }

    private fun videoFrame(s: VaultStore, target: Int): Bitmap? {
        val channel = s.openMediaSeekable(data.uuid)
        return MediaMetadataRetriever().use { r ->
            r.setDataSource(ChannelSource(channel))
            r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, target, target)
        }
    }

    class Factory(private val store: () -> VaultStore?) : Fetcher.Factory<VaultImage> {
        override fun create(data: VaultImage, options: Options, imageLoader: ImageLoader): Fetcher = VaultImageFetcher(data, store)
    }

    /** The decrypting channel as a [MediaDataSource], so the retriever reads the video without a plain file. */
    private class ChannelSource(private val channel: SeekableByteChannel) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position >= channel.size()) return -1
            channel.position(position)
            return channel.read(ByteBuffer.wrap(buffer, offset, size))
        }

        override fun getSize(): Long = channel.size()

        override fun close() = channel.close()
    }

    private companion object {
        fun decode(bytes: ByteArray, target: Int): Bitmap? = decodeOrNull {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.setTargetSampleSize(sampleSizeFor(info.size.width, info.size.height, target))
            }
        }
    }
}

object VaultImages {
    const val KEY_PREFIX = "vault:"

    fun memoryKey(image: VaultImage) = "$KEY_PREFIX${image.sessionId}:${image.uuid}:${if (image.full) "full" else "thumb"}@${image.sizePx}"

    fun request(context: Context, store: VaultStore, item: VaultItem, sizePx: Int, full: Boolean = false): ImageRequest =
        ImageRequest.Builder(context).vaultImage(context, store, item, sizePx, full).build()

    /** Points [this] request at a vault image: decrypted in memory by [VaultImageFetcher], never cached on disk. */
    fun ImageRequest.Builder.vaultImage(context: Context, store: VaultStore, item: VaultItem, sizePx: Int, full: Boolean = false): ImageRequest.Builder {
        val image = VaultImage(store.sessionId, item.uuid, full, sizePx)
        val app = context.applicationContext
        return data(image)
            .fetcherFactory(VaultImageFetcher.Factory { VaultHolder.get(app).store })
            .memoryCacheKey(memoryKey(image))
            .diskCachePolicy(CachePolicy.DISABLED)
    }

    /** Drops every decrypted vault bitmap from the app's memory cache. */
    fun purge(loader: ImageLoader) {
        val cache = loader.memoryCache ?: return
        cache.keys.filter { it.key.startsWith(KEY_PREFIX) }.forEach(cache::remove)
    }
}
