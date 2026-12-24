package com.markfoundry.gallery.ui.people

import android.content.ContentUris
import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.ml.FaceRef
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
    private val cache = LruCache<Long, ImageBitmap>(48)

    fun clear() = cache.evictAll()

    suspend fun load(context: Context, face: FaceRef): ImageBitmap? {
        cache.get(face.faceId)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, face.photoId)
                val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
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
                bmp.asImageBitmap().also { cache.put(face.faceId, it) }
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** A face crop (or a neutral silhouette while it loads or when the photo is gone). Decorative for TalkBack. */
@Composable
fun FaceCrop(face: FaceRef?, size: Dp, shape: Shape, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, face?.faceId) { value = face?.let { FaceCrops.load(context, it) } }
    Box(
        modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val img = image
        if (img != null) {
            Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
        } else {
            Icon(Icons.Outlined.Face, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
