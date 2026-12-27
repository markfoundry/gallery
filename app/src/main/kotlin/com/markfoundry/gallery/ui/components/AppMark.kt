package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.R

/**
 * The app's own mark: the two layers of the launcher icon (docs/ICON.md), drawn the way the home screen draws them. Each layer is 108 dp wide
 * with the picture in the middle 72 dp, so they are drawn 1.5 times the box and cut to it, with the corners of the brand kit's rounded square
 * (16.5 of 72). It is the same picture in the light and the dark theme: the icon is its own tile. Decorative: the name is beside it.
 */
@Composable
fun AppMark(size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * CORNER)).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val layer = Modifier.requiredSize(size * LAYER)
        for (id in listOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) {
            // High: the layers are 432 px, shown at 48 to 72 dp, so on a low density they are scaled down a lot.
            Image(ImageBitmap.imageResource(id), contentDescription = null, modifier = layer, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.High)
        }
    }
}

private const val CORNER = 16.5f / 72f
private const val LAYER = 108f / 72f
