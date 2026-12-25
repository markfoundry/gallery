package com.markfoundry.gallery.ui.drives

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Point
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * A request for the picture of one photo or video on a drive, about [sizePx] on its long side. [stamp] is its modified
 * time and size. [provided]: the provider says it makes thumbnails of its own, which are asked for first.
 */
data class DriveThumb(val uri: String, val video: Boolean, val sizePx: Int, val stamp: Long, val provided: Boolean = false) {
    val cacheKey: String get() = "drive:$uri@$sizePx#$stamp"
}

/** Thumbnail sizes: one bucket per grid, so a tile asks for what it shows and the memory cache hits when the grid comes back. */
object DriveThumbs {
    const val MIN_PX = 160
    const val MAX_PX = 512
    private const val STEP = 64

    fun bucket(widthPx: Int, columns: Int): Int {
        val tile = if (widthPx > 0 && columns > 0) widthPx / columns else MIN_PX
        val stepped = ((tile + STEP - 1) / STEP) * STEP
        return stepped.coerceIn(MIN_PX, MAX_PX)
    }

    /** How many pictures are made at once: a phone short of memory makes two. */
    fun lanes(lowRam: Boolean): Int = if (lowRam) 2 else 3

    /** The factor that brings [longSide] down to [target]; never above 1 (a small picture is not enlarged). */
    fun scale(longSide: Int, target: Int): Float = if (longSide <= target || longSide <= 0) 1f else target.toFloat() / longSide
}

class DriveThumbKeyer : Keyer<DriveThumb> {
    override fun key(data: DriveThumb, options: Options): String = data.cacheKey
}

/**
 * Makes a thumbnail of a drive's photo or video: the provider's own when it says it has one (a small file read instead
 * of the whole photo), else by decoding the file itself, scaled while decoding. The system's media database does not
 * know the drive. Reading a drive is slow, so at most [DriveThumbs.lanes] decode at once, and a tile that scrolls away
 * cancels its place in line.
 * Nothing is written to disk: the picture lives in the loader's bounded memory cache and is gone with it.
 * A file that will not decode (unplugged, unsupported, damaged) gives no image, and the tile shows its placeholder.
 */
class DriveThumbFetcher(private val data: DriveThumb, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult? = gateFor(options.context).withPermit {
        withContext(Dispatchers.IO) {
            val bitmap = try {
                (if (data.provided) providers() else null) ?: if (data.video) frame() else decode()
            } catch (e: Exception) {
                Log.w(TAG, "fetch: could not make a thumbnail, ${e.javaClass.simpleName}")
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "fetch: out of memory making a thumbnail")
                null
            } ?: return@withContext null
            ImageFetchResult(image = bitmap.asImage(), isSampled = false, dataSource = DataSource.DISK)
        }
    }

    /** The provider's own thumbnail; null when it has none for this file (the caller then decodes the file). */
    private fun providers(): Bitmap? = try {
        DocumentsContract.getDocumentThumbnail(options.context.contentResolver, Uri.parse(data.uri), Point(data.sizePx, data.sizePx), null)
    } catch (e: Exception) {
        null
    }

    private fun decode(): Bitmap {
        val source = ImageDecoder.createSource(options.context.contentResolver, Uri.parse(data.uri))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val scale = DriveThumbs.scale(max(info.size.width, info.size.height), data.sizePx)
            if (scale < 1f) decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
        }
    }

    private fun frame(): Bitmap? = MediaMetadataRetriever().use { r ->
        r.setDataSource(options.context, Uri.parse(data.uri))
        val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: data.sizePx
        val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: data.sizePx
        val scale = DriveThumbs.scale(max(w, h), data.sizePx)
        val tw = max(1, (w * scale).roundToInt())
        val th = max(1, (h * scale).roundToInt())
        r.getScaledFrameAtTime(FRAME_US, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th) ?: r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
    }

    class Factory : Fetcher.Factory<DriveThumb> {
        override fun create(data: DriveThumb, options: Options, imageLoader: ImageLoader): Fetcher = DriveThumbFetcher(data, options)
    }

    private companion object {
        const val TAG = "DriveThumb"
        const val FRAME_US = 1_000_000L

        @Volatile private var gate: Semaphore? = null

        /** One line for the whole process, sized by the phone the first time it is asked. */
        fun gateFor(context: Context): Semaphore = gate ?: synchronized(this) {
            gate ?: Semaphore(DriveThumbs.lanes(context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true)).also { gate = it }
        }
    }
}

/** The loader the drive screens draw with: its own bounded memory cache (24 MB), no disk cache, shut down with the screen. */
@Composable
fun rememberDriveImageLoader(): ImageLoader {
    val context = LocalContext.current
    val loader = remember(context) {
        ImageLoader.Builder(context)
            .components {
                add(DriveThumbKeyer())
                add(DriveThumbFetcher.Factory())
            }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_BYTES).build() }
            .diskCache(null)
            .build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    return loader
}

private const val MEMORY_BYTES = 24L * 1024 * 1024

