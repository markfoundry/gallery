package com.markfoundry.gallery.ui.thumbs

import android.net.Uri
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.data.traced
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A request for the system thumbnail of one photo or video, [sizePx] on each side. */
data class MediaThumb(val uri: Uri, val sizePx: Int) {
    /** Its memory cache key: the grid looks thumbnails up by it while loads are paused. */
    val cacheKey: String get() = "$uri@$sizePx"
}

class MediaThumbKeyer : Keyer<MediaThumb> {
    override fun key(data: MediaThumb, options: Options): String = data.cacheKey
}

/**
 * Uses ContentResolver.loadThumbnail, which the system caches. Failures (a file deleted while scrolling, a corrupt
 * image, a format the phone cannot decode, an out-of-memory in the decoder) give no image instead of a crash.
 *
 * The result says it is not sampled: its memory cache key already holds the size bucket, so a cached thumbnail suits
 * every request with that key. Coil would otherwise drop a 400 x 300 thumbnail asked for at 320 and load it again.
 */
class MediaThumbFetcher(private val data: MediaThumb, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        val bitmap = decodeOrNull {
            traced("MediaThumb.load") {
                options.context.contentResolver.loadThumbnail(data.uri, Size(data.sizePx, data.sizePx), null)
            }
        } ?: return@withContext null
        ImageFetchResult(image = bitmap.asImage(), isSampled = false, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<MediaThumb> {
        override fun create(data: MediaThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaThumbFetcher(data, options)
    }
}
