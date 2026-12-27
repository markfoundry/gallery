package com.markfoundry.gallery.ui.components

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.R
import com.markfoundry.gallery.icon.Launcher
import com.markfoundry.gallery.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app's own mark: the two layers of the launcher icon of [launcher] (docs/ICON.md), drawn the way the home screen draws them. Each layer is
 * 108 dp wide with the picture in the middle 72 dp, so they are drawn 1.5 times the box and cut to it, with the corners of the brand kit's rounded
 * square (16.5 of 72). The caller passes the entry the App icon setting and the phone's theme want ([com.markfoundry.gallery.icon.AppIconPolicy.target],
 * as the launcher switch reads them), so the light icon shows here when the home screen gets it. Decorative: the name is beside it.
 *
 * The layers are decoded off the main thread, at a power-of-two sample of their 432 px ([MarkLayers.sampleSize]) and then scaled to the pixels they
 * are drawn at, so a low density gets a smooth picture and not one bilinear step from 432 px. The last pair decoded is kept for the next time.
 */
@Composable
fun AppMark(size: Dp, launcher: Launcher, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { (size * LAYER).roundToPx() }
    val resources = LocalContext.current.resources
    val layers by produceState(MarkLayers.cached(launcher, px), launcher, px) {
        value = MarkLayers.cached(launcher, px) ?: withContext(Dispatchers.Default) { MarkLayers.load(resources, launcher, px) }
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * CORNER)).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val layer = Modifier.requiredSize(size * LAYER)
        for (bitmap in layers.orEmpty()) {
            Image(bitmap, contentDescription = null, modifier = layer, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High)
        }
    }
}

/** Which layers a launcher entry has, and how they are decoded for a size. */
internal object MarkLayers {
    private const val TAG = "AppMark"

    /** The colour layers of [launcher]'s adaptive icon (mipmap-anydpi `ic_launcher` and `ic_launcher_light`), background first. */
    fun of(launcher: Launcher): List<Int> = when (launcher) {
        Launcher.DARK -> listOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)
        Launcher.LIGHT -> listOf(R.drawable.ic_launcher_light_background, R.drawable.ic_launcher_light_foreground)
    }

    /**
     * The largest power of two that a [source] px image can be decoded at (`inSampleSize`) and still be at least [target] px: what is left to
     * scale is less than two times, which a bilinear filter does without the aliasing of a big step (432 px at 108 px on mdpi is four times).
     */
    fun sampleSize(source: Int, target: Int): Int {
        var sample = 1
        while (target > 0 && source / (sample * 2) >= target) sample *= 2
        return sample
    }

    private class Decoded(val launcher: Launcher, val px: Int, val layers: List<ImageBitmap>)

    @Volatile
    private var last: Decoded? = null

    fun cached(launcher: Launcher, px: Int): List<ImageBitmap>? = last?.takeIf { it.launcher == launcher && it.px == px }?.layers

    /** [launcher]'s layers at [px] by [px]; null when one could not be decoded (the box stays empty). Off the main thread. */
    fun load(resources: Resources, launcher: Launcher, px: Int): List<ImageBitmap>? {
        val layers = ArrayList<ImageBitmap>(2)
        for (id in of(launcher)) {
            layers += decode(resources, id, px) ?: run {
                Log.w(TAG, "load: a layer of ${launcher.name} could not be decoded")
                return null
            }
        }
        last = Decoded(launcher, px, layers)
        return layers
    }

    private fun decode(resources: Resources, id: Int, px: Int): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(resources, id, bounds)
        if (bounds.outWidth <= 0 || px <= 0) return null
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, px) }
        val sampled = BitmapFactory.decodeResource(resources, id, options) ?: return null
        val sized = if (sampled.width == px && sampled.height == px) sampled else Bitmap.createScaledBitmap(sampled, px, px, true).also { if (it !== sampled) sampled.recycle() }
        return sized.asImageBitmap()
    }
}

private const val CORNER = 16.5f / 72f
private const val LAYER = 108f / 72f
