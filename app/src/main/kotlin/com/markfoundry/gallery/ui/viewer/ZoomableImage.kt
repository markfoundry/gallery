package com.markfoundry.gallery.ui.viewer

import android.graphics.drawable.Animatable as AnimatableDrawable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.toSize
import coil3.asDrawable
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.ZoomMath
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Zoom and pan of one photo. Scale 1 is "fitted"; [offset] moves the picture's centre in screen pixels.
 * Animations (double tap, settle, fling) run one at a time: a new touch stops the running one.
 */
@Stable
internal class ZoomState(private val decay: DecayAnimationSpec<Offset>) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var container by mutableStateOf(Size.Zero)
    /** The picture's own aspect (from the decoded image, which already has EXIF rotation applied). */
    var imageSize by mutableStateOf(Size.Zero)
    var maxScale by mutableFloatStateOf(4f)

    private var job: Job? = null

    val zoomed: Boolean get() = scale > 1.01f

    /** The fitted size at scale 1. */
    val content: Size
        get() {
            val (w, h) = ZoomMath.fit(imageSize.width, imageSize.height, container.width, container.height)
            return Size(w, h)
        }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun reset() {
        stop()
        scale = 1f
        offset = Offset.Zero
    }

    fun atHorizontalEdge(dx: Float): Boolean = ZoomMath.atHorizontalEdge(offset.x, dx, content.width, scale, container.width)

    /** One step of a pinch or pan. [focal] is relative to the container centre. */
    fun transform(focal: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(MIN_PINCH, maxScale * OVERSHOOT)
        val x = ZoomMath.zoomAround(focal.x, offset.x, scale, newScale) + pan.x
        val y = ZoomMath.zoomAround(focal.y, offset.y, scale, newScale) + pan.y
        scale = newScale
        offset = clamped(Offset(x, y), newScale)
    }

    /** After the fingers lift: spring back inside the limits, or keep gliding. */
    fun end(scope: CoroutineScope, focal: Offset, velocity: Offset) {
        when {
            scale < 1f -> animateTo(scope, 1f, Offset.Zero)
            scale > maxScale -> animateTo(scope, maxScale, focal)
            zoomed && velocity.getDistance() > 200f -> fling(scope, velocity)
        }
    }

    fun doubleTap(scope: CoroutineScope, focal: Offset, zoomedScale: Float) {
        val target = ZoomMath.doubleTapTarget(scale, zoomedScale.coerceAtMost(maxScale))
        animateTo(scope, target, focal)
    }

    private fun animateTo(scope: CoroutineScope, target: Float, focal: Offset) {
        stop()
        val startScale = scale
        val startOffset = offset
        job = scope.launch {
            animate(startScale, target, animationSpec = tween(260, easing = FastOutSlowInEasing)) { v, _ ->
                scale = v
                // The point under the finger stays put; the bounds bring the picture back to centre at 1x.
                offset = clamped(
                    Offset(
                        ZoomMath.zoomAround(focal.x, startOffset.x, startScale, v),
                        ZoomMath.zoomAround(focal.y, startOffset.y, startScale, v),
                    ),
                    v,
                )
            }
        }
    }

    private fun fling(scope: CoroutineScope, velocity: Offset) {
        stop()
        job = scope.launch {
            AnimationState(Offset.VectorConverter, offset, velocity).animateDecay(decay) {
                val c = clamped(value, scale)
                offset = c
                // Both axes against a wall: nothing left to glide.
                if (abs(c.x - value.x) > 0.5f && abs(c.y - value.y) > 0.5f) cancelAnimation()
            }
        }
    }

    private fun clamped(o: Offset, s: Float): Offset {
        val c = content
        return Offset(ZoomMath.clamp(o.x, c.width, s, container.width), ZoomMath.clamp(o.y, c.height, s, container.height))
    }

    private companion object {
        const val MIN_PINCH = 0.7f
        const val OVERSHOOT = 1.25f
    }
}

@Composable
internal fun rememberZoomState(): ZoomState {
    val decay = rememberSplineBasedDecay<Offset>()
    return remember { ZoomState(decay) }
}

/**
 * A photo that zooms and pans. At scale 1 single-finger drags are left alone so the pager and the
 * swipe-down gesture get them; once zoomed, drags pan the photo, and a drag that starts against the
 * left or right edge goes to the pager. While zoomed in, a sharp tile of the visible part is decoded
 * from the original (see [DetailLayer]).
 */
@Composable
internal fun ZoomableImage(
    item: MediaItem,
    state: ZoomState,
    isCurrent: Boolean,
    doubleTapScale: Float,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    val zoomTarget by rememberUpdatedState(doubleTapScale)
    var fromFull by remember(item.id) { mutableStateOf(false) }
    var thumbGone by remember(item.id) { mutableStateOf(false) }
    var animated by remember(item.id) { mutableStateOf(false) }

    LaunchedEffect(item.id) {
        if (item.width > 0 && item.height > 0) state.imageSize = Size(item.width.toFloat(), item.height.toFloat())
    }
    // Keep the thumbnail under the full image until its cross-fade is done, so nothing flashes.
    LaunchedEffect(fromFull) {
        if (fromFull) {
            delay(CROSSFADE_MS + 60L)
            thumbGone = true
        }
    }
    // A photo you swiped away is back to fit when you return to it.
    LaunchedEffect(isCurrent) { if (!isCurrent) state.reset() }
    LaunchedEffect(state.container, state.imageSize, doubleTapScale) {
        // Zoom far enough to see single pixels (twice over), and always at least the double-tap level.
        val longSide = max(item.width, item.height).toFloat()
        val fitted = max(state.content.width, state.content.height)
        val native = if (fitted > 0f) longSide / fitted else 1f
        state.maxScale = maxOf(3f, doubleTapScale, native * 2f).coerceAtMost(24f)
    }

    // Decoded to fit the screen (not the original size): sharp at 1x, and a 50 MP photo costs no more than
    // any other. Sized from the container, so a wrong first guess at the aspect cannot make it soft.
    val boxW = state.container.width.toInt()
    val boxH = state.container.height.toInt()
    val request = remember(item.id, boxW, boxH) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(boxW.coerceAtLeast(1), boxH.coerceAtLeast(1))
            .crossfade(CROSSFADE_MS)
            .apply { if (item.mime in ANIMATED_MIMES) decoderFactory(AnimatedImageDecoder.Factory()) }
            .build()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged {
                val size = it.toSize()
                if (size != state.container) {
                    state.container = size
                    state.reset()
                }
            }
            .pointerInput(item.id) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { p -> state.doubleTap(scope, p - center(), zoomTarget) },
                )
            }
            .pointerInput(item.id) { zoomGestures(state, scope) },
        contentAlignment = Alignment.Center,
    ) {
        val c = state.content
        if (c.width > 0f && c.height > 0f) {
            Box(
                Modifier
                    .size(with(density) { c.width.toDp() }, with(density) { c.height.toDp() })
                    .graphicsLayer {
                        scaleX = state.scale
                        scaleY = state.scale
                        translationX = state.offset.x
                        translationY = state.offset.y
                    },
            ) {
                // The system thumbnail shows at once; the screen-sized decode replaces it.
                if (!thumbGone) {
                    AsyncImage(
                        model = MediaThumb(item.uri, THUMB_PX),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { s ->
                            if (!fromFull) s.painter.intrinsicSize.takeIf { it.isSpecified }?.let { state.imageSize = it }
                        },
                    )
                }
                AsyncImage(
                    model = request,
                    contentDescription = item.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { s ->
                        s.painter.intrinsicSize.takeIf { it.isSpecified && it.width > 0f }?.let { state.imageSize = it }
                        animated = s.result.image.asDrawable(context.resources) is AnimatableDrawable
                        fromFull = true
                    },
                )
                if (!animated && item.mime in DETAIL_MIMES) {
                    DetailLayer(item, state, active = isCurrent && fromFull)
                }
            }
        }
    }
}

private fun PointerInputScope.center() = Offset(size.width / 2f, size.height / 2f)

/**
 * Claims a gesture only when it is a pinch, or a pan of a zoomed photo that is not pushing against
 * the side the user is dragging towards. Otherwise it consumes nothing.
 */
private suspend fun PointerInputScope.zoomGestures(state: ZoomState, scope: CoroutineScope) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        state.stop()
        val slop = viewConfiguration.touchSlop
        var owner: Boolean? = null
        var zoom = 1f
        var pan = Offset.Zero
        var focal = Offset.Zero
        val tracker = VelocityTracker()
        var lastCount = 0
        var singleFinger = true
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (owner == null) {
                if (event.changes.any { it.isConsumed }) {
                    owner = false
                } else {
                    zoom *= event.calculateZoom()
                    pan += event.calculatePan()
                    val zoomMotion = abs(1 - zoom) * event.calculateCentroidSize(useCurrent = false)
                    if (pressed.size >= 2) {
                        if (zoomMotion > slop || pan.getDistance() > slop) owner = true
                    } else if (pan.getDistance() > slop) {
                        val horizontal = abs(pan.x) > abs(pan.y)
                        owner = state.zoomed && !(horizontal && state.atHorizontalEdge(pan.x))
                    }
                }
            }
            if (owner == false) continue
            if (owner == true) {
                val centroid = event.calculateCentroid(useCurrent = false)
                if (centroid.isSpecified) {
                    focal = centroid - center()
                    state.transform(focal, event.calculatePan(), event.calculateZoom())
                }
                if (pressed.size != lastCount) tracker.resetTracking()
                if (pressed.size > 1) singleFinger = false
                lastCount = pressed.size
                val lead = pressed.first()
                tracker.addPosition(lead.uptimeMillis, lead.position)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        }
        if (owner == true) {
            // A fling only makes sense after a plain one-finger pan.
            val velocity = if (singleFinger && lastCount == 1) tracker.calculateVelocity().let { Offset(it.x, it.y) } else Offset.Zero
            state.end(scope, focal, velocity)
        }
    }
}

private const val THUMB_PX = 512
private const val CROSSFADE_MS = 150
private val ANIMATED_MIMES = setOf("image/gif", "image/webp", "image/heif", "image/heic", "image/avif")
/** Formats BitmapRegionDecoder reads. */
private val DETAIL_MIMES = setOf("image/jpeg", "image/png", "image/webp", "image/heif", "image/heic")
