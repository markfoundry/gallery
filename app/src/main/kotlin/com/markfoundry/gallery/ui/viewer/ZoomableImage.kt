package com.markfoundry.gallery.ui.viewer

import android.graphics.drawable.Animatable as AnimatableDrawable
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.compose.AsyncImage
import coil3.gif.AnimatedImageDecoder
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.domain.ZoomMath
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.OnBlack
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import com.markfoundry.gallery.ui.viewer.lift.LiftText
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Zoom and pan of one photo. Scale 1 is "fitted"; [offset] moves the picture's centre in screen pixels.
 * Animations (double tap, settle, fling) run one at a time: a new touch stops the running one.
 */
@Stable
internal class ZoomState(private val decay: DecayAnimationSpec<Offset>, private val motion: MotionTokens) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var container by mutableStateOf(Size.Zero)
    /** The picture's own aspect (from the decoded image, which already has EXIF rotation applied). */
    var imageSize by mutableStateOf(Size.Zero)
    var maxScale by mutableFloatStateOf(ZoomLimits.MAX)

    private var job: Job? = null

    val zoomed: Boolean get() = ZoomLimits.isZoomed(scale)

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

    /** One step of a pinch or pan. [focal] is relative to the container centre. Rubber-bands past 1x and the ceiling. */
    fun transform(focal: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(ZoomLimits.pinchRange(maxScale))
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

    /** Accessibility zoom: one double-tap step in or back to fit, around the centre. */
    fun stepZoom(scope: CoroutineScope, zoomIn: Boolean, zoomedScale: Float) {
        animateTo(scope, if (zoomIn) (scale * zoomedScale).coerceAtMost(maxScale) else 1f, Offset.Zero)
    }

    private fun animateTo(scope: CoroutineScope, target: Float, focal: Offset) {
        stop()
        val startScale = scale
        val startOffset = offset
        job = scope.launch {
            // Double tap and the settle after a pinch use the spatial spring (design 7); reduced motion snaps.
            animate(startScale, target, animationSpec = motion.spatial()) { v, _ ->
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

}

@Composable
internal fun rememberZoomState(): ZoomState {
    val decay = rememberSplineBasedDecay<Offset>()
    val motion = LocalMotion.current
    return remember(motion) { ZoomState(decay, motion) }
}

/**
 * How the current page's photo sits while it is dragged down (design 7.2) or the info sheet is open (5.10). All three
 * are read at layout or draw time, so following the finger never recomposes the page.
 */
@Stable
internal class PagePose(
    /** Finger offset of a dismiss drag (0 when none), px. */
    val drag: State<Offset>,
    /** The viewer height, px. */
    val height: State<Float>,
    /** The info sheet's visible height, px (0 when closed). */
    val sheet: State<Float>,
    /** The sheet's half detent, px. */
    val sheetHalf: State<Float>,
    /** Status bar + top bar, px: the photo stays below it while the sheet is open. */
    val topChrome: State<Float>,
)

/**
 * A photo that zooms and pans. At scale 1 single-finger drags are left alone so the pager and the swipe-down gesture
 * get them; once zoomed, drags pan the photo, and a drag that starts against the left or right edge goes to the pager
 * (design 5.7: paging is locked while zoomed, except by pulling past an edge). While zoomed, a sharp tile of the
 * visible part is decoded from the original (see [DetailLayer]).
 *
 * Opening shows the grid's own thumbnail in the first frame (same memory-cache entry), then the screen-sized decode
 * cross-fades in; after 600 ms without it a 2 dp line shows under the top bar. A file that cannot be read keeps the
 * thumbnail with a pill saying so.
 */
@Composable
internal fun ZoomableImage(
    item: MediaItem,
    state: ZoomState,
    isCurrent: Boolean,
    doubleTapScale: Float,
    description: String,
    pose: PagePose,
    /** True on the page that follows a dismiss drag. */
    dismissing: Boolean,
    tileCorner: Dp,
    shared: Boolean,
    onTap: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    onRemoveMissing: () -> Unit,
    modifier: Modifier = Modifier,
    /** Press and hold (Motion Photos play while held); [onHoldEnd] runs on release. */
    onHold: (() -> Unit)? = null,
    onHoldEnd: () -> Unit = {},
    // formats: the way out when the photo cannot be decoded here (FormatStates.kt).
    onOpenWith: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    /** A screen reader's way to lift the subject (press and hold needs a finger on it): null where the lift is not offered. */
    onLiftSubject: (() -> Unit)? = null,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val tap by rememberUpdatedState(onTap)
    val hold by rememberUpdatedState(onHold)
    val holdEnd by rememberUpdatedState(onHoldEnd)
    val zoomTarget by rememberUpdatedState(doubleTapScale)
    var fromFull by remember(item.id) { mutableStateOf(false) }
    var failed by remember(item.id) { mutableStateOf(false) }
    var thumbGone by remember(item.id) { mutableStateOf(false) }
    var animated by remember(item.id) { mutableStateOf(false) }
    val motion = LocalMotion.current
    val zoomed by remember(state) { derivedStateOf { state.zoomed } }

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
    // Left the app: the pages next to this one let go of their screen-sized photos (ViewerDecodeSize.keepsFull), and show
    // the thumbnail until they are decoded again on return. Decided on pause, while frames are still drawn: Compose
    // composes nothing once the activity is stopped. The activity's own state, not the route's (a route is not resumed
    // while it animates in or follows a back gesture).
    val owner = LocalActivity.current as? LifecycleOwner ?: LocalLifecycleOwner.current
    val appInFront = owner.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val keepsFull = ViewerDecodeSize.keepsFull(isCurrent, appInFront)
    LaunchedEffect(keepsFull) {
        if (!keepsFull) {
            fromFull = false
            thumbGone = false
        }
    }

    // Decoded to fit the screen (not the original size): sharp at 1x, and a 50 MP photo costs no more than any other.
    val boxW = state.container.width.toInt()
    val boxH = state.container.height.toInt()
    // Not before the page is measured: a 1 x 1 request makes Coil ask the decoder for a 0 px side on any photo wider than 2:1 or taller
    // (every phone screenshot), the decoder throws, and the page then says "damaged or incomplete" for good (onError below).
    val request = remember(item.id, item.modifiedSec, boxW, boxH) {
        ViewerDecodeSize.request(boxW, boxH) { w, h ->
            ImageRequest.Builder(context)
                .data(item.uri)
                .size(w, h)
                .memoryCacheKeyExtra("modified", item.modifiedSec.toString())
                // A screen-sized photo is up to 10 MB, and as a hardware bitmap it counts as Graphics: a dozen of them would push the
                // grid's thumbnails out of the shared memory cache. The grid's tiles and the thumbnail below stay cached.
                .memoryCachePolicy(CachePolicy.DISABLED)
                .crossfade(if (motion.reduced) 0 else CROSSFADE_MS)
                .apply { if (FormatSupport.mayAnimate(item.mime, item.name)) decoderFactory(AnimatedImageDecoder.Factory()) }
                .build()
        }
    }
    // The grid's tile bitmap is already in memory: it is the first frame, while the larger thumbnail loads behind it.
    val gridKey = remember(item.id) { gridThumbKey(context, item) }
    val thumb = remember(item.id, item.modifiedSec) {
        ImageRequest.Builder(context)
            .data(MediaThumb.revealed(item, THUMB_PX))
            .size(THUMB_PX)
            .placeholderMemoryCacheKey(gridKey)
            .build()
    }
    // "Remove from library" only when the file itself is gone (5.7), not when it is merely unreadable.
    val missing by produceState(false, item.id, failed) {
        value = failed && withContext(Dispatchers.IO) {
            MissingFile.isMissing(MediaAccess.current(context)) { context.contentResolver.openFileDescriptor(item.uri, "r")?.close() }
        }
    }
    val slow by produceState(false, item.id, fromFull, failed) {
        value = false
        if (!fromFull && !failed && isCurrent) {
            delay(SLOW_DECODE_MS)
            value = true
        }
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
            .semantics {
                contentDescription = description
                customActions = listOfNotNull(
                    CustomAccessibilityAction("Zoom in") { state.stepZoom(scope, true, zoomTarget); true },
                    CustomAccessibilityAction("Zoom out") { state.stepZoom(scope, false, zoomTarget); true },
                    CustomAccessibilityAction("Next") { onNext(); true },
                    CustomAccessibilityAction("Previous") { onPrevious(); true },
                    CustomAccessibilityAction("Close") { onClose(); true },
                    onLiftSubject?.let { lift -> CustomAccessibilityAction(LiftText.LIFT_ACTION) { lift(); true } },
                )
            }
            // A long press only means something on a Motion Photo (5.9); elsewhere it must not swallow a slow drag.
            .pointerInput(item.id, onHold != null) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { p -> state.doubleTap(scope, p - center(), zoomTarget) },
                    onLongPress = if (onHold != null) ({ if (!state.zoomed) hold?.invoke() }) else null,
                    onPress = {
                        tryAwaitRelease()
                        holdEnd()
                    },
                )
            }
            .pointerInput(item.id) { zoomGestures(state, scope) },
        contentAlignment = Alignment.Center,
    ) {
        // The fitted box exists from the first frame (the item's stored size until a decode reports its own), so the
        // shared element has its target at once rather than a frame or two later, after onSizeChanged and an effect.
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val maxW = constraints.maxWidth.toFloat()
            val maxH = constraints.maxHeight.toFloat()
            val known = state.imageSize.takeIf { it.width > 0f && it.height > 0f }
                ?: item.takeIf { it.width > 0 && it.height > 0 }?.let { Size(it.width.toFloat(), it.height.toFloat()) }
            val c = if (known != null) ZoomMath.fit(known.width, known.height, maxW, maxH).let { (w, h) -> Size(w, h) } else Size(maxW, maxH)
            Box(
                Modifier
                    .pose(pose, c, dismissing)
                    .size(with(density) { c.width.toDp() }, with(density) { c.height.toDp() })
                    .viewerSharedBounds(item.id, enabled = shared && !zoomed, tileCorner = tileCorner, dragCorner = { if (dismissing) DismissMath.cornerFraction(pose.drag.value.y, pose.height.value) else 0f })
                    .graphicsLayer {
                        val corner = if (dismissing) DismissMath.cornerFraction(pose.drag.value.y, pose.height.value) else 0f
                        if (corner > 0f) {
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(tileCorner * corner)
                            clip = true
                        }
                    }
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
                        model = thumb,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { s ->
                            if (!fromFull) s.painter.intrinsicSize.takeIf { it.isSpecified }?.let { state.imageSize = it }
                        },
                    )
                }
                if (!failed && request != null && keepsFull) {
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                        onSuccess = { s ->
                            s.painter.intrinsicSize.takeIf { it.isSpecified && it.width > 0f }?.let { state.imageSize = it }
                            animated = s.result.image.asDrawable(context.resources) is AnimatableDrawable
                            fromFull = true
                        },
                        onError = { failed = true },
                    )
                }
                if (!animated && FormatSupport.regionDecodes(item.mime)) {
                    DetailLayer(item, state, active = isCurrent && fromFull)
                }
                overlay()
            }
        }
        AnimatedVisibility(
            visible = slow && isCurrent,
            enter = fadeIn(motion.effects()),
            exit = fadeOut(motion.effects()),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility)
                .padding(top = VIEWER_TOP_BAR_HEIGHT),
        ) {
            // Dot: a row of 7 dp dots, which a forced 2 dp height would clip; OnBlack keeps its red head readable on the black page.
            val dot = LocalUiStyle.current.isDot
            OnBlack {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().then(if (dot) Modifier else Modifier.height(ViewerSizes.loadingBar)),
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.2f),
                )
            }
        }
        AnimatedVisibility(visible = failed, enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = 0.9f)) {
            val problem = ImageProblem.of(missing, item.mime, item.name, android.os.Build.VERSION.SDK_INT)
            // A file another app handed over is not the library's to remove.
            ImageProblemState(problem, FormatSupport.label(item.mime, item.name), onOpenWith, onShare, onRemoveMissing.takeIf { item.source == null })
        }
    }
}

/**
 * Places the photo for its pose: shrunk about its centre and moved with the finger while dragged down (done in
 * layout, so the shared element flies from where the photo really is when the drag lets go), or scaled and lifted
 * above the info sheet (done in a graphics layer: the sheet moves every frame, and a layout read here made the whole
 * photo subtree re-measure on each of them, which is what made the swipe up laggy).
 */
internal fun Modifier.pose(pose: PagePose, content: Size, dismissing: Boolean): Modifier = this
    .layout { measurable, constraints ->
        val w = content.width.roundToInt().coerceAtLeast(1)
        val h = content.height.roundToInt().coerceAtLeast(1)
        val drag = if (dismissing) pose.drag.value else Offset.Zero
        val s = DismissMath.scale(drag.y, pose.height.value)
        val sw = (w * s).roundToInt().coerceAtLeast(1)
        val sh = (h * s).roundToInt().coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(sw, sh))
        val lw = w.coerceAtMost(constraints.maxWidth)
        val lh = h.coerceAtMost(constraints.maxHeight)
        layout(lw, lh) {
            placeable.place(((lw - sw) / 2f + drag.x).roundToInt(), ((lh - sh) / 2f + drag.y).roundToInt())
        }
    }
    .graphicsLayer {
        val sheet = pose.sheet.value
        if (sheet > 0f) {
            val fit = SheetMath.photoScale(sheet, pose.height.value, content.height, pose.sheetHalf.value, pose.topChrome.value)
            scaleX = fit
            scaleY = fit
            translationY = SheetMath.photoShift(sheet, pose.height.value, pose.sheetHalf.value, pose.topChrome.value)
        }
    }

/** The largest grid thumbnail of [item] already in the memory cache, if any (design 7.1: same bitmap, first frame). */
private fun gridThumbKey(context: android.content.Context, item: MediaItem): MemoryCache.Key? {
    val prefix = "${item.uri}@"
    val keys = SingletonImageLoader.get(context).memoryCache?.keys ?: return null
    return keys.filter { it.key.startsWith(prefix) }.maxByOrNull { it.key.substringAfter('@').toIntOrNull() ?: 0 }
}

/** Removes every cached image of [item] (after a rotation the old pixels must not come back). */
internal suspend fun forgetCachedImages(context: android.content.Context, item: MediaItem) = withContext(Dispatchers.Main) {
    val cache = SingletonImageLoader.get(context).memoryCache ?: return@withContext
    val uri = item.uri.toString()
    cache.keys.filter { it.key == uri || it.key.startsWith("$uri@") }.forEach { cache.remove(it) }
}

private fun PointerInputScope.center() = Offset(size.width / 2f, size.height / 2f)

/**
 * Claims a gesture only when it is a pinch, or a pan of a zoomed photo that is not pushing against
 * the side the user is dragging towards. Otherwise it consumes nothing.
 */
// vault3: internal (was private) so the vault viewer zooms with the same gesture.
internal suspend fun PointerInputScope.zoomGestures(state: ZoomState, scope: CoroutineScope) {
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
private const val CROSSFADE_MS = 120
private const val SLOW_DECODE_MS = 600L

