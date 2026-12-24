package com.markfoundry.gallery.vault.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.gallery.vault.VaultStore
import com.markfoundry.gallery.vault.sampleSizeFor
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A vault image for Coil: the item's thumbnail, or the full picture for the viewer, at about [sizePx]. */
data class VaultImage(val sessionId: String, val uuid: String, val full: Boolean, val sizePx: Int)

/**
 * Decrypts into memory and decodes from memory; nothing is written to any cache folder. The result is an
 * [ImageFetchResult] (a decoded bitmap), so no Coil decoder runs and no temporary file is created. Requests
 * turn the disk cache off, and memory-cache keys carry the unlock session, so [purge] on lock (and a new
 * session after unlock) means a locked vault's bitmaps are never shown again.
 */
class VaultImageFetcher(
    private val data: VaultImage,
    private val store: () -> VaultStore?,
) : Fetcher {
    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        val s = store()?.takeIf { it.isOpen && it.sessionId == data.sessionId } ?: return@withContext null
        val bytes = try {
            if (data.full) s.openMedia(data.uuid).use { it.readBytes() } else s.readThumb(data.uuid)
        } catch (_: Exception) {
            null
        } ?: return@withContext null
        val bitmap = decode(bytes, data.sizePx) ?: return@withContext null
        ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.MEMORY)
    }

    class Factory(private val store: () -> VaultStore?) : Fetcher.Factory<VaultImage> {
        override fun create(data: VaultImage, options: Options, imageLoader: ImageLoader): Fetcher = VaultImageFetcher(data, store)
    }

    private companion object {
        fun decode(bytes: ByteArray, target: Int): Bitmap? = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.setTargetSampleSize(sampleSizeFor(info.size.width, info.size.height, target))
            }
        } catch (_: Exception) {
            null
        }
    }
}

object VaultImages {
    const val KEY_PREFIX = "vault:"

    fun memoryKey(image: VaultImage) = "$KEY_PREFIX${image.sessionId}:${image.uuid}:${if (image.full) "full" else "thumb"}@${image.sizePx}"

    fun request(context: Context, store: VaultStore, item: VaultItem, sizePx: Int, full: Boolean = false): ImageRequest {
        val data = VaultImage(store.sessionId, item.uuid, full, sizePx)
        return ImageRequest.Builder(context)
            .data(data)
            .fetcherFactory(VaultImageFetcher.Factory { VaultHolder.get(context).store })
            .memoryCacheKey(memoryKey(data))
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }

    /** Drops every decrypted vault bitmap from the app's memory cache. */
    fun purge(loader: ImageLoader) {
        val cache = loader.memoryCache ?: return
        cache.keys.filter { it.key.startsWith(KEY_PREFIX) }.forEach(cache::remove)
    }
}
