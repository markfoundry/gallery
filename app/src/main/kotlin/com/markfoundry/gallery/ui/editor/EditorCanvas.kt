package com.markfoundry.gallery.ui.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.SourceFrame
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.viewer.ViewerDecodeSize
import com.markfoundry.gallery.ui.viewer.viewerSharedBounds

/** Canvas zoom and pan (pinch in every tool but Crop, 5.11). */
@Immutable
internal data class ZoomPan(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f)

/** What a finger did on the canvas, in canvas pixels. */
internal sealed interface CanvasEvent {
    data class Down(val at: Offset, val stylus: Boolean, val pressure: Float) : CanvasEvent
    data class Move(val at: Offset, val pressure: Float, val pastSlop: Boolean, val delta: Offset) : CanvasEvent

    /** A second finger arrived: whatever one finger started is dropped (two fingers pan and zoom, never draw). */
    data object Cancel : CanvasEvent

    /** The last finger of a two-finger gesture lifted (after [Cancel] and [Transform]s; no [Up] follows). */
    data object End : CanvasEvent
    data class Up(val at: Offset, val pastSlop: Boolean, val total: Offset) : CanvasEvent
    data class Transform(val centroid: Offset, val zoom: Float, val pan: Offset) : CanvasEvent
}

/** A tool's use of the canvas. True when it used the event; otherwise a move pans a zoomed canvas and a pinch zooms. */
internal fun interface CanvasHandler {
    fun handle(e: CanvasEvent, m: MarkMapping?): Boolean
}

/**
 * The canvas of Adjust, Filters and Markup (5.11): the rendered edit fitted with 16 dp margins and 8 dp corners, or the
 * original while [showOriginal] (an instant swap, no fade, so differences show). Before the first render the viewer's
 * cached image stands in, and the box is the viewer's shared element, so the photo flies in from the viewer. A change
 * of [fadeKey] (the filter) cross-fades the picture over 120 ms. [overlay] draws on top in canvas pixels (live ink).
 */
@Composable
internal fun EditorCanvas(
    item: MediaItem,
    frame: SourceFrame?,
    shown: Rendered?,
    original: ImageBitmap?,
    showOriginal: Boolean,
    zoom: ZoomPan,
    onZoom: (ZoomPan) -> Unit,
    handler: CanvasHandler,
    fadeKey: Any?,
    actions: (MarkMapping?, Float, Float) -> List<CustomAccessibilityAction>,
    modifier: Modifier = Modifier,
    overlay: DrawScope.(MarkMapping) -> Unit = {},
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val img = if (showOriginal && original != null) original else shown?.image
        val (iw, ih) = when {
            img != null -> img.width to img.height
            frame != null -> frame.orientedWidth to frame.orientedHeight
            item.width > 0 && item.height > 0 -> item.width to item.height
            else -> 1 to 1
        }
        val view = CanvasView(w, h, iw, ih, zoom.zoom, zoom.x, zoom.y)
        val mapping = if (!showOriginal && shown != null && frame != null) {
            MarkMapping(view.copy(imageW = shown.image.width, imageH = shown.image.height), shown.toOutput, frame.orientedWidth, frame.orientedHeight, shown.outW)
        } else {
            null
        }
        val currentView by rememberUpdatedState(view)
        val currentMapping by rememberUpdatedState(mapping)
        val currentHandler by rememberUpdatedState(handler)
        val currentOnZoom by rememberUpdatedState(onZoom)
        val a11y = actions(mapping, w, h)

        Box(
            Modifier
                .align(Alignment.Center)
                .size(with(density) { (iw * view.fit).toDp() }, with(density) { (ih * view.fit).toDp() })
                .viewerSharedBounds(item.id, enabled = true, tileCorner = Corners.none, dragCorner = { 0f })
                .graphicsLayer {
                    scaleX = zoom.zoom
                    scaleY = zoom.zoom
                    translationX = zoom.x
                    translationY = zoom.y
                }
                .clip(RoundedCornerShape(EditorMetrics.canvasCorner))
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            when {
                // Compare is an instant swap: the original replaces the picture with no fade.
                showOriginal && original != null -> Image(original, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                img != null -> FadingImage(img, fadeKey)
                else -> CachedPhoto(item, (iw * view.fit).toInt(), (ih * view.fit).toInt())
            }
        }

        Canvas(
            Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = if (showOriginal) EditorCopy.ORIGINAL else EditorCopy.EDITED_PHOTO
                    if (a11y.isNotEmpty()) customActions = a11y
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var multi = false
                        var past = false
                        var last = down.position
                        currentHandler.handle(CanvasEvent.Down(down.position, down.type == PointerType.Stylus, down.pressure), currentMapping)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val pressed = ev.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                val up = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.first()
                                currentHandler.handle(if (multi) CanvasEvent.End else CanvasEvent.Up(up.position, past, up.position - down.position), currentMapping)
                                break
                            }
                            if (pressed.size >= 2) {
                                if (!multi) {
                                    multi = true
                                    currentHandler.handle(CanvasEvent.Cancel, currentMapping)
                                }
                                val z = ev.calculateZoom()
                                val pan = ev.calculatePan()
                                val c = ev.calculateCentroid(useCurrent = true)
                                if (!currentHandler.handle(CanvasEvent.Transform(c, z, pan), currentMapping)) {
                                    currentOnZoom(currentView.transformed(c.x, c.y, z, pan.x, pan.y).toZoomPan())
                                }
                                ev.changes.forEach { it.consume() }
                            } else if (!multi) {
                                val ch = pressed.first()
                                if (!past && (ch.position - down.position).getDistance() > viewConfiguration.touchSlop) past = true
                                val used = currentHandler.handle(CanvasEvent.Move(ch.position, ch.pressure, past, ch.position - last), currentMapping)
                                if (!used && past && currentView.isZoomed) {
                                    val d = ch.position - last
                                    currentOnZoom(currentView.transformed(ch.position.x, ch.position.y, 1f, d.x, d.y).toZoomPan())
                                }
                                last = ch.position
                                ch.consume()
                            }
                        }
                    }
                },
        ) {
            mapping?.let { overlay(it) }
        }

        if (showOriginal) OriginalPill(Modifier.align(Alignment.TopCenter).padding(top = Spacing.s))
    }
}

private fun CanvasView.toZoomPan() = ZoomPan(zoom, panX, panY)

/** The "Original" pill while comparing (5.11): white on a black 55% pill, the only way text sits on a photo. */
@Composable
private fun OriginalPill(modifier: Modifier) {
    Box(modifier.background(Color.Black.copy(alpha = PILL_ALPHA), CircleShape).padding(horizontal = Spacing.sm, vertical = Spacing.xs)) {
        Text(EditorCopy.ORIGINAL, style = MaterialTheme.typography.labelLarge, color = Color.White)
    }
}

/** The picture, with the previous one fading out over it when [key] changes (a new filter, 5.14). */
@Composable
private fun FadingImage(img: ImageBitmap, key: Any?) {
    val motion = LocalMotion.current
    val last = remember { arrayOf<Any?>(key, img) }
    // Read before this composition's SideEffect moves [last] on: the picture of the previous key.
    val leaving = remember(key) { if (last[0] != key) last[1] as ImageBitmap? else null }
    SideEffect {
        last[0] = key
        last[1] = img
    }
    val fade = remember { Animatable(0f) }
    var fading by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(key) {
        if (leaving == null) return@LaunchedEffect
        fading = leaving
        try {
            fade.snapTo(1f)
            fade.animateTo(0f, motion.tweenOrFade(FILTER_FADE_MS))
        } finally {
            fading = null
        }
    }
    Image(img, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
    fading?.let { Image(it, contentDescription = null, contentScale = ContentScale.FillBounds, alpha = fade.value, modifier = Modifier.fillMaxSize()) }
}

/** The viewer's image from Coil's memory cache (same key), for the first frames while the preview decodes. */
@Composable
private fun CachedPhoto(item: MediaItem, wPx: Int, hPx: Int) {
    val context = LocalContext.current
    // Not before the canvas has a size: a 1 x 1 request fails to decode on a photo wider than 2:1 (see ViewerDecodeSize), and wastes the work.
    val request = remember(item.id, item.modifiedSec, wPx, hPx) {
        ViewerDecodeSize.request(wPx, hPx) { w, h ->
            ImageRequest.Builder(context)
                .data(item.uri)
                .size(w, h)
                .memoryCacheKeyExtra("modified", item.modifiedSec.toString())
                .build()
        }
    }
    if (request != null) AsyncImage(request, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
}

private const val FILTER_FADE_MS = 120
private const val PILL_ALPHA = 0.55f
