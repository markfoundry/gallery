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
import com.markfoundry.gallery.data.decodeOrNull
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
import kotlinx.coroutines.withContext

/**
 * Face crops for the People screens: decoded from the photo at the size needed, kept in memory only
 * (never in a disk cache), and dropped with the process.
 */
object FaceCrops {
    private const val SIDE_PX = 256
    private val cache = LruCache<Long, Entry>(48)
    private val folders = LruCache<Long, String>(256)

    /** What a cached crop was made for: [folderKey] is its photo's folder, [blurred] whether the crop is the blurred one. */
    internal data class Mark(val folderKey: String?, val blurred: Boolean) {
        /**
         * Still the right crop for [now]: a folder blurred (or shown) after the crop was made needs the other picture.
         * A crop made while nothing was blurred never looked up its folder ([folderKey] null): it stays only until a
         * folder is blurred.
         */
        fun validFor(now: PrivateFolders): Boolean = if (folderKey == null) !now.any else now.isBlurred(folderKey) == blurred
    }

    private class Entry(val image: ImageBitmap, val mark: Mark)

    fun clear() {
        cache.evictAll()
        folders.evictAll()
    }

    /** A crop already in memory that is right for [now] (statsblur: the blurred folders), so a page coming back draws it in its first frame. */
    fun cached(faceId: Long, now: PrivateFolders = PrivateBlur.current): ImageBitmap? =
        cache.get(faceId)?.takeIf { it.mark.validFor(now) }?.image

    suspend fun load(context: Context, face: FaceRef): ImageBitmap? {
        val now = PrivateBlur.current
        cached(face.faceId, now)?.let { return it }
        return withContext(Dispatchers.IO) {
            decodeOrNull {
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
                // statsblur: a face from a photo in a blurred folder is only ever kept (and drawn) blurred.
                val key = if (now.any) folderKey(context, face.photoId) else null
                val blurred = key != null && now.isBlurred(key)
                val shown = if (blurred) blurredCopy(bmp) else bmp
                shown.asImageBitmap().also { cache.put(face.faceId, Entry(it, Mark(key, blurred))) }
            }
        }
    }

    /** The album key of [photoId]'s folder, the one the library uses ([Albums.keyOf]); "" when it cannot be read. */
    private fun folderKey(context: Context, photoId: Long): String {
        folders.get(photoId)?.let { return it }
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoId)
        val key = context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.BUCKET_DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) (c.getString(0).orEmpty()).ifEmpty { c.getString(1).orEmpty() } else "" }.orEmpty()
        return key.also { folders.put(photoId, it) }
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
    // statsblur: read here, so marking a folder (or showing the blurred ones) loads the right picture again.
    val folders = PrivateBlur.current
    val cached = remember(face?.faceId, folders) { face?.let { FaceCrops.cached(it.faceId, folders) } }
    // produceState keeps its old value when the key changes (a new cover), so start each face from its own cache entry.
    val image by produceState(cached, face?.faceId, folders) {
        value = cached
        if (cached == null) value = face?.let { FaceCrops.load(context, it) }
    }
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
