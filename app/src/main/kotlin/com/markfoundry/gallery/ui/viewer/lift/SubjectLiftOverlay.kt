package com.markfoundry.gallery.ui.viewer.lift

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.viewer.ZoomState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The lift on one photo, in the photo's zoomed layer like Live Text's lines (so it follows pinch and pan, and a press is read in the
 * layer's own pixels, already through zoom and pan): the press-and-hold detector, and what is drawn while a press is worked on or a
 * subject is lifted. Nothing here consumes a move, so a swipe still pages and a pinch still zooms (and both put the lift back); only
 * the release of a press that was taken is consumed, so it does not also toggle the chrome. [enabled] is false for a Motion Photo
 * (hold-to-play is theirs), for a photo the lift is not for, and for a page that is not the current one.
 */
@Composable
internal fun BoxScope.SubjectLiftOverlay(item: MediaItem, lift: SubjectLift, zoom: ZoomState, enabled: Boolean) {
    val density = LocalDensity.current
    val slopPx = with(density) { (Spacing.touchTarget / 2).toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val box by rememberUpdatedState(size)
    // A pinch, a pan or a double tap zoom moves the photo under the lift: it goes.
    LaunchedEffect(lift, zoom, item.id) {
        snapshotFlow { zoom.scale to zoom.offset }.drop(1).collect { if (lift.isActive(item.id)) lift.dismiss() }
    }
    Box(
        Modifier
            .matchParentSize()
            .onSizeChanged { size = it }
            .then(if (enabled) Modifier.sharedPointerInput(item.id) { liftGestures(item, lift, zoom, { box }, slopPx) } else Modifier),
    ) {
        if (lift.isActive(item.id)) LiftScene(lift, zoom)
    }
}

private enum class Hold { UP, MOVED, MULTI, CONSUMED }

private class Watched(val ended: Hold, val change: PointerInputChange)

/** Follows the finger that went [down] until it lifts, moves past [slop], is joined by another, or is taken by someone else. Consumes nothing. [pass]: the Initial pass is where a release is read when it must be taken before the siblings and parents see it. */
private suspend fun AwaitPointerEventScope.watch(down: PointerInputChange, slop: Float, pass: PointerEventPass = PointerEventPass.Main): Watched {
    while (true) {
        val event = awaitPointerEvent(pass)
        val c = event.changes.firstOrNull { it.id == down.id } ?: return Watched(Hold.CONSUMED, down)
        if (event.changes.count { it.pressed } > 1) return Watched(Hold.MULTI, c)
        if (c.isConsumed) return Watched(Hold.CONSUMED, c)
        if (!c.pressed) return Watched(Hold.UP, c)
        if ((c.position - down.position).getDistance() > slop) return Watched(Hold.MOVED, c)
    }
}

private suspend fun PointerInputScope.liftGestures(item: MediaItem, lift: SubjectLift, zoom: ZoomState, boxSize: () -> IntSize, slopPx: Float) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val touchSlop = viewConfiguration.touchSlop
        val longMs = viewConfiguration.longPressTimeoutMillis
        if (lift.isActive(item.id)) {
            // A subject is lifted (or being found): a tap puts it back and is not also a tap on the photo; a drag or a pinch puts it back and goes on.
            val gone = watch(down, touchSlop, PointerEventPass.Initial)
            if (gone.ended == Hold.UP) gone.change.consume()
            lift.dismiss()
            return@awaitEachGesture
        }
        // Half the hold: the finger is still, so the photo is read and the model asked for the whole picture, ready for the press.
        val warmAt = longMs / 2
        if (withTimeoutOrNull(warmAt) { watch(down, touchSlop) } != null) return@awaitEachGesture
        lift.warm(item)
        if (withTimeoutOrNull(longMs - warmAt) { watch(down, touchSlop) } != null) {
            lift.cancelWarm()
            return@awaitEachGesture
        }
        val box = boxSize()
        val at = LiftGeometry.press(down.position.x, down.position.y, box.width.toFloat(), box.height.toFloat())
        val slop = LiftGeometry.slopOfLong(slopPx, zoom.scale, box.width.toFloat(), box.height.toFloat())
        if (at == null || !lift.press(item, PressPoint(at.x, at.y, slop), at.x, at.y)) {
            lift.cancelWarm()
            return@awaitEachGesture
        }
        // The press was taken. The finger usually lifts before the answer is in; that must not be a tap, and moving off puts it back.
        val after = watch(down, touchSlop, PointerEventPass.Initial)
        if (after.ended == Hold.UP) after.change.consume() else lift.dismiss()
    }
}

@Composable
private fun LiftScene(lift: SubjectLift, zoom: ZoomState) {
    val look = LiftLook.of(LocalMotion.current.reduced)
    val density = LocalDensity.current
    val stroke = with(density) { ViewerSizes.motionRingStroke.toPx() }
    val ringRadius = with(density) { (Spacing.l + Spacing.xs).toPx() }
    val dotRadius = with(density) { (Spacing.xs / 2).toPx() }
    // Only while there is something to move: a still photo with no lift runs no animation, and reduced motion runs none at all.
    val lap: State<Float>? = if (look.shimmer) {
        rememberInfiniteTransition(label = "liftLap").animateFloat(0f, 1f, infiniteRepeatable(tween(LiftLook.SHIMMER_MS, easing = LinearEasing)), label = "lap")
    } else {
        null
    }
    val breath: State<Float>? = if (look.pulse) {
        rememberInfiniteTransition(label = "liftBreath").animateFloat(0f, 1f, infiniteRepeatable(tween(LiftLook.PULSE_MS, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    } else {
        null
    }
    val phase = lift.phase
    Canvas(Modifier.fillMaxSize()) {
        // This layer is zoomed: strokes and rings keep their size on the screen by being drawn 1 / scale as big in here.
        val zoomScale = zoom.scale.coerceAtLeast(1f)
        when (phase) {
            is LiftPhase.Working -> drawRing(Offset(phase.u * size.width, phase.v * size.height), ringRadius / zoomScale, dotRadius / zoomScale, breath?.value ?: 0.5f)
            is LiftPhase.Lifted<LiftArt> -> drawLifted(phase.art, look.shown(zoom.scale, zoom.scale * zoom.content.width, phase.art.previewW), lift.progress.value.coerceIn(0f, 1f), stroke / zoomScale, lap?.value ?: 0f)
            LiftPhase.Idle -> Unit
        }
    }
}

/** The ring of dots at the finger while the model works: white over a dark halo, so it shows on a white wall and a black one. */
private fun DrawScope.drawRing(centre: Offset, radius: Float, dot: Float, breath: Float) {
    val r = radius * (1f + 0.18f * breath)
    val a = 0.55f + 0.35f * breath
    for (i in 0 until RING_DOTS) {
        val angle = 2.0 * PI * i / RING_DOTS
        val at = Offset(centre.x + (r * cos(angle)).toFloat(), centre.y + (r * sin(angle)).toFloat())
        drawCircle(Color.Black.copy(alpha = 0.4f * a), radius = dot * 1.7f, center = at)
        drawCircle(Color.White.copy(alpha = a), radius = dot, center = at)
    }
}

private fun DrawScope.drawLifted(art: LiftArt, look: LiftLook, progress: Float, stroke: Float, lap: Float) {
    val k = size.width / art.previewW
    val box = art.box
    val dim = Color.Black.copy(alpha = look.dim * progress)
    val rise = 1f + look.rise * progress
    val pivot = Offset((box.left + box.right) / 2f * k, (box.top + box.bottom) / 2f * k)
    if (look.picture) {
        drawRect(dim)
    } else {
        // Zoomed in, the photo under this is sharp from its original: the subject is not drawn over it, the rest is dimmed round the outline.
        withTransform({ scale(k, k, Offset.Zero) }) {
            clipPath(art.outline, ClipOp.Difference) { drawRect(dim, size = Size(art.previewW.toFloat(), art.previewH.toFloat())) }
        }
    }
    withTransform({ scale(rise, rise, pivot) }) {
        if (look.picture) {
            drawImage(
                art.shadow,
                dstOffset = IntOffset(((box.left - art.shadowMargin) * k).roundToInt(), ((box.top - art.shadowMargin + art.shadowDy) * k).roundToInt()),
                dstSize = IntSize((art.shadow.width * 2 * k).roundToInt(), (art.shadow.height * 2 * k).roundToInt()),
                alpha = progress,
                filterQuality = FilterQuality.Low,
            )
            drawImage(
                art.subject,
                dstOffset = IntOffset((box.left * k).roundToInt(), (box.top * k).roundToInt()),
                dstSize = IntSize((box.width * k).roundToInt(), (box.height * k).roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
        // The outline is a vector in the preview's pixels: widths are given in this layer's pixels, so they go through the same scales.
        withTransform({ scale(k, k, Offset.Zero) }) {
            val width = stroke / k / rise
            for (loop in art.loops) {
                if (loop.length < 1f) continue
                fun style(w: Float, effect: PathEffect? = null) = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect)
                drawPath(loop.path, Color.Black.copy(alpha = HALO * progress), style = style(width * HALO_WIDTH))
                drawPath(loop.path, Color.White.copy(alpha = 0.9f * progress), style = style(width))
                if (look.shimmer && loop.length > SHIMMER_MIN_LENGTH) {
                    // One bright stretch running round the edge, a lap every few seconds.
                    val on = loop.length * SHIMMER_SHARE
                    val effect = PathEffect.dashPathEffect(floatArrayOf(on, loop.length - on), lap * loop.length)
                    drawPath(loop.path, Color.White.copy(alpha = progress), style = style(width * SHIMMER_WIDTH, effect))
                }
            }
        }
    }
}

/** Dots in the ring at the finger. Taste. */
private const val RING_DOTS = 12
private const val HALO = 0.55f
private const val HALO_WIDTH = 2.5f

/** The bright stretch is this share of the outline's length and this much wider than it; very short outlines are not shimmered (preview pixels). Taste. */
private const val SHIMMER_SHARE = 0.14f
private const val SHIMMER_WIDTH = 1.7f
private const val SHIMMER_MIN_LENGTH = 40f

/**
 * `pointerInput`, but sharing the touches with the siblings under it in the same layer (Live Text's lines): the lift's box covers the
 * whole photo and sits on top, and a plain `pointerInput` there would take every touch, so that no line could be tapped on a photo
 * that offers the lift. Both get the events; the lift consumes only the release of a press it took (or of the tap that puts it away).
 */
private fun Modifier.sharedPointerInput(key: Any?, handler: suspend PointerInputScope.() -> Unit): Modifier = this then SharedPointerInputElement(key, handler)

private class SharedPointerInputElement(private val key: Any?, private val handler: suspend PointerInputScope.() -> Unit) : ModifierNodeElement<SharedPointerInputNode>() {
    override fun create() = SharedPointerInputNode(handler)

    override fun update(node: SharedPointerInputNode) = node.replace(handler)

    // Like pointerInput(key): the handler is started again only when the key changes.
    override fun equals(other: Any?) = other is SharedPointerInputElement && other.key == key

    override fun hashCode() = key.hashCode()
}

private class SharedPointerInputNode(private var handler: suspend PointerInputScope.() -> Unit) : DelegatingNode(), PointerInputModifierNode {
    private val delegate = delegate(SuspendingPointerInputModifierNode { handler() })

    fun replace(next: suspend PointerInputScope.() -> Unit) {
        handler = next
        delegate.resetPointerInputHandler()
    }

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = delegate.onPointerEvent(pointerEvent, pass, bounds)

    override fun onCancelPointerInput() = delegate.onCancelPointerInput()

    override fun sharePointerInputWithSiblings() = true
}
