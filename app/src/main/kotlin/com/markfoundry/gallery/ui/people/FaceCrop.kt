package com.markfoundry.gallery.ui.people

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.thumbs.ThumbBlur
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Face crops for the People screens: decoded from the photo at the size needed, kept in memory only
 * (never in a disk cache), and dropped with the process.
 */
object FaceCrops {
    private const val SIDE_PX = 256
    private const val KEPT = 48
    private val cache = LruCache<Long, Entry>(KEPT)

    // A crop decodes the whole photo scaled so the face comes out SIDE_PX wide: up to the full 12 MP (48 MB) for a small
    // face. A page of faces opening at once would hold twenty or more of those; two at a time fill the page almost as fast.
    private val decodes = DecodeLimit(2)

    /** What a cached crop was made as: [blurred] is whether it is the blurred picture of a blurred folder. */
    internal data class Mark(val blurred: Boolean) {
        /**
         * Still the right crop for [now]. [folderNow] is the album key of the photo's folder as the library has it now
         * (a photo moved into or out of a blurred folder is blurred or sharp by where it is, not where it was); null when
         * the library does not say. With nothing blurred now (no folder marked, or all shown) only a sharp crop is right,
         * whatever the folder.
         */
        fun validFor(now: PrivateFolders, folderNow: String?): Boolean =
            if (!now.any || now.revealed) !blurred else folderNow != null && now.isBlurred(folderNow) == blurred
    }

    private class Entry(val image: ImageBitmap, val mark: Mark)

    /** True when a crop of a photo in [folderOf] is the blurred picture under [now]. */
    internal fun blurredFor(now: PrivateFolders, folderOf: String?): Boolean =
        // A folder nobody could name (the lookup failed, the photo is not in the list) is hidden, not shown: failing open leaks.
        now.any && !now.revealed && (folderOf.isNullOrEmpty() || now.isBlurred(folderOf))

    fun clear() {
        cache.evictAll()
    }

    /** Memory is wanted elsewhere (the app left the screen, or worse): keeps [share] of the crops, the last ones drawn. About 260 KB each. */
    fun trim(share: Double) {
        cache.trimToSize((KEPT * share).toInt())
    }

    /** A crop already in memory that is right for [now] and [folderNow], so a page coming back draws it in its first frame. */
    fun cached(faceId: Long, now: PrivateFolders = PrivateBlur.current, folderNow: String? = null): ImageBitmap? =
        cache.get(faceId)?.takeIf { it.mark.validFor(now, folderNow) }?.image

    /** [folderNow]: the folder of [face]'s photo in the library now, when known (else it is read from MediaStore when it matters). */
    suspend fun load(context: Context, face: FaceRef, now: PrivateFolders = PrivateBlur.current, folderNow: String? = null): ImageBitmap? {
        cached(face.faceId, now, folderNow)?.let { return it }
        return withContext(Dispatchers.IO) {
            decodes.limited {
                decodeOrNull {
                    // The library did not say where the photo is (People outside the library, a photo not in the list yet) while a
                    // folder is blurred: read it fresh, then look again, the crop in memory may be the right one for that folder.
                    // Inside the guard: a lookup that throws gives the silhouette, never a sharp face.
                    val folder = folderNow ?: if (now.any && !now.revealed) folderKey(context, face.photoId) else null
                    if (folderNow == null && folder != null) cached(face.faceId, now, folder)?.let { return@limited it }
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, face.photoId)
                    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width
                        val h = info.size.height
                        // A square 1.6 times the face, scaled so it comes out about SIDE_PX wide.
                        val side = max(face.box.w * w, face.box.h * h) * 1.6f
                        val scale = min(1f, SIDE_PX / side)
                        val tw = max(1, (w * scale).roundToInt())
                        val th = max(1, (h * scale).roundToInt())
                        d.setTargetSize(tw, th)
                        val s = side * scale
                        val cx = (face.box.x + face.box.w / 2f) * tw
                        val cy = (face.box.y + face.box.h / 2f) * th
                        val l = (cx - s / 2f).roundToInt().coerceIn(0, tw - 1)
                        val t = (cy - s / 2f).roundToInt().coerceIn(0, th - 1)
                        d.crop = Rect(l, t, (l + s.roundToInt()).coerceIn(l + 1, tw), (t + s.roundToInt()).coerceIn(t + 1, th))
                    }
                    // statsblur: a face from a photo in a blurred folder is only ever kept (and drawn) blurred. The folder is the
                    // photo's now (read fresh, never remembered: a photo moved since is blurred or not by its new folder).
                    val blurred = now.any && !now.revealed && blurredFor(now, folder)
                    val shown = if (blurred) blurredCopy(bmp) else bmp
                    shown.asImageBitmap().also { cache.put(face.faceId, Entry(it, Mark(blurred))) }
                }
            }
        }
    }

    /** The album key of [photoId]'s folder, the one the library uses ([Albums.keyOf]); "" when it cannot be read. */
    private fun folderKey(context: Context, photoId: Long): String {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoId)
        return context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) (c.getString(0).orEmpty()).ifEmpty { c.getString(1).orEmpty() } else "" }.orEmpty()
    }

    private fun blurredCopy(source: Bitmap): Bitmap {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        val soft = ThumbBlur.blurred(pixels, source.width, source.height)
        source.recycle()
        return Bitmap.createBitmap(soft.pixels, soft.width, soft.height, Bitmap.Config.ARGB_8888)
    }
}

/**
 * At most [permits] blocks at a time; the others wait their turn without holding a thread. One that was cancelled while it
 * waited (its tile scrolled away) runs nothing.
 */
internal class DecodeLimit(permits: Int) {
    private val turns = Semaphore(permits)

    suspend fun <T> limited(block: suspend () -> T): T = turns.withPermit {
        currentCoroutineContext().ensureActive()
        block()
    }
}

/** The library by photo id, set by People: where each photo is now. Absent elsewhere (a crop then reads its folder itself). */
internal val LocalFacePhotos = compositionLocalOf<Map<Long, MediaItem>?> { null }

/**
 * A face crop (or a neutral silhouette while it loads or when the photo is gone). Decorative for TalkBack. A crop
 * already in memory shows at once; one that had to be decoded fades in over 120 ms (design 2.9).
 */
@Composable
fun FaceCrop(face: FaceRef?, size: Dp, shape: Shape, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    // Dot's placeholder role is surfaceContainer (DESIGN-DOT 3.1); Standard keeps the brighter one.
    val placeholder = if (LocalUiStyle.current.isDot) scheme.surfaceContainer else scheme.surfaceContainerHighest
    // statsblur: read here, so marking a folder (or showing the blurred ones) loads the right picture again, and so does
    // a photo that moved to another folder (the library says where it is now).
    val folders = PrivateBlur.current
    val folderNow = face?.let { f -> LocalFacePhotos.current?.get(f.photoId)?.let(Albums::keyOf) }
    val cached = remember(face?.faceId, folders, folderNow) { face?.let { FaceCrops.cached(it.faceId, folders, folderNow) } }
    // produceState keeps its old value when the key changes (a new cover, a folder just marked) until its producer runs,
    // which is after the first frame with the new key: the value is stored with the keys it was made for, and a value
    // made for other keys never draws, so a crop that was sharp is not shown for one frame once its folder is blurred.
    val keys = listOf(face?.faceId, folders, folderNow)
    val made by produceState(keys to cached, keys) {
        value = keys to cached
        if (cached == null) value = keys to face?.let { FaceCrops.load(context, it, folders, folderNow) }
    }
    val image = currentOrCached(made, keys, cached)
    val shown = remember(face?.faceId) { Animatable(if (cached != null) 1f else 0f) }
    LaunchedEffect(image) { if (image != null && shown.value < 1f) shown.animateTo(1f, motion.tweenOrFade(FADE_IN_MS)) }
    Box(
        modifier.size(size).clip(shape).background(placeholder),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Face, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(size / 2))
        val img = image
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).graphicsLayer { alpha = shown.value })
        }
    }
}

private const val FADE_IN_MS = 120

/** The picture [made] for [keys] while those are the current keys, else [cached]: what was made for other keys never draws. */
internal fun <K, I> currentOrCached(made: Pair<K, I?>, keys: K, cached: I?): I? = if (made.first == keys) made.second else cached
