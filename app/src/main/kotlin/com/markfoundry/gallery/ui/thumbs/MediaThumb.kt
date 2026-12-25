package com.markfoundry.gallery.ui.thumbs

import android.graphics.Bitmap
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
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.data.traced
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A request for the system thumbnail of one photo or video, [sizePx] on each side. [version] is the item's
 * [ThumbVersions] number when the request was made: a photo whose file was replaced in place (same uri) gets a new
 * key, so no screen shows the old picture from memory. [blurred] asks for the blurred tile of a private folder
 * ([ThumbBlur]): it has its own key, and the sharp thumbnail is never kept.
 *
 * Screens never build one by hand: [of] asks the private folders (docs/PRIVATE-BLUR.md), and a test fails on any
 * other call of the constructor.
 */
data class MediaThumb(val uri: Uri, val sizePx: Int, val version: Long = ThumbVersions.of(uri.toString()), val blurred: Boolean = false) {
    /** Its memory cache key: the grid looks thumbnails up by it while loads are paused. */
    val cacheKey: String get() = ThumbVersions.key(uri.toString(), sizePx, version, blurred)

    companion object {
        /**
         * The thumbnail of [item]: blurred when its folder is (and not revealed). Reading [PrivateBlur.current] inside a
         * composition makes that composition draw again when the folders change.
         */
        fun of(item: MediaItem, sizePx: Int, folders: PrivateFolders = PrivateBlur.current): MediaThumb =
            MediaThumb(item.uri, sizePx, blurred = folders.isBlurred(item))

        /** As [of], for a grid that asked the folders once for all its tiles: [blurred] is their answer for [item]. */
        fun of(item: MediaItem, sizePx: Int, blurred: Boolean): MediaThumb = MediaThumb(item.uri, sizePx, blurred = blurred)

        /** The sharp thumbnail, for the viewer: the user opened this photo on purpose ("Blur also in the viewer" is its own gate). */
        fun revealed(item: MediaItem, sizePx: Int): MediaThumb = MediaThumb(item.uri, sizePx)
    }
}

/**
 * How many times each item's file was replaced in place in this process ("Replace original", "Write to the file"):
 * the uri stays, the pixels or the metadata do not. Memory only: the memory cache it keys does not outlive the process
 * either. Free when nothing was replaced (one empty-map check).
 */
object ThumbVersions {
    private val versions = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun of(uri: String): Long = if (versions.isEmpty()) 0L else versions[uri] ?: 0L

    /** The file behind [uri] changed: every thumbnail asked for from now on has a new key. */
    fun bump(uri: String): Long = versions.merge(uri, 1L, Long::plus) ?: 1L

    /** "content://.../42@320", then "content://.../42@320#1" after the first replace; "~blur" at the end for a blurred tile. */
    fun key(uri: String, sizePx: Int, version: Long, blurred: Boolean = false): String {
        val base = if (version == 0L) "$uri@$sizePx" else "$uri@$sizePx#$version"
        return if (blurred) "$base~blur" else base
    }

    /** True for any memory cache key of [uri]'s thumbnails or of its full picture (the viewer keys by the uri itself). */
    fun isKeyOf(key: String, uri: String): Boolean = key == uri || key.startsWith("$uri@")

    /** [uri]'s file was replaced: a new version, and its old pictures leave [cache]. Main thread (Coil's cache is not locked for us). */
    fun replaced(cache: coil3.memory.MemoryCache?, uri: String) {
        bump(uri)
        cache?.keys?.filter { isKeyOf(it.key, uri) }?.forEach { cache.remove(it) }
    }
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
                val px = ThumbBlur.decodePx(data.sizePx, data.blurred) // a blurred tile ends as 24 px: no full-size decode
                options.context.contentResolver.loadThumbnail(data.uri, Size(px, px), null)
            }
        } ?: return@withContext null
        // A blurred request gets only the blurred picture: the sharp bitmap is recycled here and never reaches a cache.
        val shown = if (data.blurred) (decodeOrNull { traced("MediaThumb.blur") { blurred(bitmap) } } ?: return@withContext null) else bitmap
        ImageFetchResult(image = shown.asImage(), isSampled = false, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<MediaThumb> {
        override fun create(data: MediaThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            MediaThumbFetcher(data, options)
    }
}

/** [source] as the small blurred bitmap of [ThumbBlur]; [source] is recycled. */
internal fun blurred(source: Bitmap): Bitmap {
    val soft = source.let { src ->
        // A hardware bitmap cannot be read: copy it to memory first.
        val readable = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) ?: return@let null else src
        val pixels = IntArray(readable.width * readable.height)
        readable.getPixels(pixels, 0, readable.width, 0, 0, readable.width, readable.height)
        val out = ThumbBlur.blurred(pixels, readable.width, readable.height)
        if (readable !== src) readable.recycle()
        out
    } ?: throw IllegalStateException("MediaThumb.blur: the thumbnail could not be read")
    source.recycle()
    return Bitmap.createBitmap(soft.pixels, soft.width, soft.height, Bitmap.Config.ARGB_8888)
}
