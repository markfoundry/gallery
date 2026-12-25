package com.markfoundry.gallery.ui.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotateRad
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import com.markfoundry.gallery.edit.Aspect
import com.markfoundry.gallery.edit.EditOp
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.Geometry
import com.markfoundry.gallery.edit.GeometryMath
import com.markfoundry.gallery.edit.ResetScope
import com.markfoundry.gallery.edit.SourceFrame
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A quarter turn or mirror the user asked for, so the canvas animates it (undo and reset just snap). */
internal enum class CropMove { TURN_LEFT, FLIP }

/** Shared by the crop controls (which ask for a move) and the crop canvas (which plays it). */
@Stable
internal class CropMotion {
    var expected: CropMove? by mutableStateOf(null)
}

/**
 * The crop canvas (5.12): the upright photo ([upright], rendered once for its flip and turns) turned by the straighten
 * angle under a fixed frame, the outside dimmed 60%. Drag a handle to resize (keeping the chosen aspect), drag inside
 * to move the photo, pinch to scale it; on release the frame re-centres and the photo re-fits with the spatial spring.
 * The rule of thirds shows while a finger is down. TalkBack gets custom actions instead of handles.
 */
@Composable
internal fun CropCanvas(
    upright: Rendered?,
    state: EditState,
    frame: SourceFrame,
    motion: CropMotion,
    onPush: (EditOp) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalMotion.current
    val density = LocalDensity.current
    val g = state.geometry
    val (uw, uh) = GeometryMath.uprightSize(frame, g)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val margin = with(density) { EditorMetrics.handleTouch.toPx() / 2 }.toDouble()
    val w = size.width.toDouble()
    val h = size.height.toDouble()
    val rest = if (w > 0 && h > 0) CropMath.rest(g, uw, uh, w, h, margin) else null

    // A gesture in progress overrides the rest pose; after it, [settle] runs from where it ended to the new rest.
    var gesture by remember { mutableStateOf<CropPose?>(null) }
    var from by remember { mutableStateOf<CropPose?>(null) }
    val settle = remember { Animatable(1f) }
    var touching by remember { mutableStateOf(false) }
    val grid by animateFloatAsState(if (touching) 1f else 0f, tokens.effects(), label = "thirds")
    val scope = rememberCoroutineScope()

    val pose = gesture ?: rest?.let { r -> from?.takeIf { settle.isRunning }?.lerp(r, settle.value.toDouble()) ?: r }
    val latest by rememberUpdatedState(pose)
    val latestRest by rememberUpdatedState(rest)
    // The gesture handler outlives recompositions: read the edit and the render through these.
    val latestGeometry by rememberUpdatedState(g)
    val latestUpright by rememberUpdatedState(upright)
    val latestState by rememberUpdatedState(state)
    val ratio = CropMath.lockedRatio(g.aspect, uw, uh)
    val minFrame = with(density) { EditorMetrics.minFrame.toPx() }.toDouble()
    val touch = with(density) { EditorMetrics.handleTouch.toPx() / 2 }.toDouble()

    fun commit(p: CropPose) {
        val now = latestGeometry
        val crop = CropMath.cropOf(p, uw, uh)
        from = p
        gesture = null
        if (crop != now.crop) onPush(EditOp.Crop(crop, now.aspect))
        scope.launch {
            settle.snapTo(0f)
            settle.animateTo(1f, tokens.spatial())
        }
    }

    // Rotate left and flip (5.12: 250 ms): the last picture turns or mirrors in place, then the new one takes over.
    val turn = remember { Animatable(0f) }
    val mirror = remember { Animatable(1f) }
    val zoom = remember { Animatable(1f) }
    var snapshot by remember { mutableStateOf<Shown?>(null) }
    var drawn by remember { mutableStateOf<Shown?>(null) }
    LaunchedEffect(g.quarterTurns, g.flipH) {
        val move = motion.expected
        motion.expected = null
        val last = drawn
        val next = latestRest
        if (move == null || last == null || next == null) {
            // Undo, reset, or a restart mid-turn: snap, never leave the canvas turned.
            snapshot = null
            turn.snapTo(0f)
            mirror.snapTo(1f)
            zoom.snapTo(1f)
            return@LaunchedEffect
        }
        snapshot = last
        val spec = tokens.tweenOrFade<Float>(ROTATE_MS)
        when (move) {
            CropMove.TURN_LEFT -> {
                val target = (next.frame.width / last.pose.frame.height).toFloat()
                launch { zoom.animateTo(target, spec) }
                turn.animateTo(-QUARTER, spec)
            }
            CropMove.FLIP -> mirror.animateTo(-1f, spec)
        }
        // Hold the old picture until the new one is rendered, so nothing flashes.
        snapshotFlow { latestUpright?.state to PreviewRender.uprightState(latestState) }.first { (shown, wanted) -> shown == wanted }
        snapshot = null
        turn.snapTo(0f)
        mirror.snapTo(1f)
        zoom.snapTo(1f)
    }

    // Only a picture rendered for this flip and turn goes with this pose: right after a turn the pose is new but the
    // render is not, and the last matching pair stands in.
    val matching = upright?.takeIf { it.state == PreviewRender.uprightState(state) }?.image
    val describe = cropActions(rest, uw, uh, w, h, enabled) { commit(it) }
    Canvas(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            // The picture reaches past the frame; nothing of it may show outside the canvas (a turn included).
            .clipToBounds()
            .graphicsLayer {
                rotationZ = turn.value
                scaleX = mirror.value * zoom.value
                scaleY = zoom.value
                transformOrigin = TransformOrigin.Center
            }
            .semantics {
                contentDescription = EditorCopy.CROP_FRAME
                customActions = describe
            }
            .pointerInput(enabled, uw, uh, ratio, size) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val start = latest ?: return@awaitEachGesture
                    val handle = CropMath.handleAt(start.frame, down.position.x.toDouble(), down.position.y.toDouble(), touch)
                    var base = start
                    var pinch = 1.0
                    var pinching = false
                    var moved = false
                    touching = true
                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            if (!pinching) {
                                pinching = true
                                base = gesture ?: start
                                pinch = 1.0
                            }
                            pinch *= ev.calculateZoom().toDouble()
                            gesture = CropMath.zoom(base, pinch, uw, uh, w, h)
                            moved = true
                        } else if (!pinching) {
                            val d = pressed[0].position - down.position
                            if (!moved && d.getDistance() < viewConfiguration.touchSlop) continue
                            moved = true
                            gesture = if (handle != null) {
                                CropMath.dragHandle(start, handle, d.x.toDouble(), d.y.toDouble(), ratio, minFrame, uw, uh, w, h)
                            } else {
                                CropMath.move(start, d.x.toDouble(), d.y.toDouble(), uw, uh, w, h)
                            }
                        }
                        ev.changes.forEach { it.consume() }
                    }
                    touching = false
                    val end = gesture
                    if (moved && end != null) commit(end) else gesture = null
                }
            },
    ) {
        val shown = snapshot ?: matching?.let { img -> pose?.let { Shown(img, it, uw, uh) } } ?: drawn
        if (shown != null) {
            drawPicture(shown.image, shown.pose, shown.uw)
            drawFrame(shown.pose.frame, grid, shown.outline())
        }
    }
    SideEffect { if (snapshot == null && matching != null && pose != null) drawn = Shown(matching, pose, uw, uh) }
}

/** A drawn crop picture with the upright size it was laid out for (a turn changes it before the new render). */
private class Shown(val image: ImageBitmap, val pose: CropPose, val uw: Int, val uh: Int) {
    /** The picture's edge on screen. */
    fun outline() = Path().apply {
        val corners = listOf(0.0 to 0.0, uw.toDouble() to 0.0, uw.toDouble() to uh.toDouble(), 0.0 to uh.toDouble())
        corners.forEachIndexed { i, (x, y) ->
            val (sx, sy) = pose.toScreen(x, y)
            if (i == 0) moveTo(sx.toFloat(), sy.toFloat()) else lineTo(sx.toFloat(), sy.toFloat())
        }
        close()
    }
}

/** The upright photo at `O + K R(theta) u` (u in full-size upright pixels; the bitmap is a smaller copy). */
private fun DrawScope.drawPicture(img: ImageBitmap, p: CropPose, uw: Int) {
    val q = img.width.toDouble() / uw
    translate(p.ox.toFloat(), p.oy.toFloat()) {
        rotateRad(p.theta.toFloat(), pivot = Offset.Zero) {
            scale((p.k / q).toFloat(), (p.k / q).toFloat(), pivot = Offset.Zero) {
                drawImage(img)
            }
        }
    }
}

/** Dim outside, thin border, thirds while touching ([grid] 0..1), L-shaped corner and bar edge handles. */
private fun DrawScope.drawFrame(f: Box, grid: Float, picture: Path) {
    val r = Rect(f.l.toFloat(), f.t.toFloat(), f.r.toFloat(), f.b.toFloat())
    val outside = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(Offset.Zero, size))
        addRect(r)
    }
    // Dim only the picture: the canvas around it stays the editor's background.
    clipPath(picture) { drawPath(outside, Color.Black.copy(alpha = DIM)) }
    val hair = EditorMetrics.handleStroke.toPx() / 3
    if (grid > 0f) {
        val line = Color.White.copy(alpha = GRID * grid)
        for (i in 1..2) {
            val x = r.left + r.width * i / 3
            val y = r.top + r.height * i / 3
            drawLine(line, Offset(x, r.top), Offset(x, r.bottom), hair)
            drawLine(line, Offset(r.left, y), Offset(r.right, y), hair)
        }
    }
    drawRect(Color.White.copy(alpha = BORDER), r.topLeft, Size(r.width, r.height), style = Stroke(hair))
    val s = EditorMetrics.handleStroke.toPx()
    val arm = minOf(EditorMetrics.handleArm.toPx(), r.width / 3, r.height / 3)
    val o = s / 2
    val white = Color.White
    // Corners: an L hugging each corner from outside.
    for ((cx, cy, sx, sy) in listOf(
        Corner(r.left, r.top, 1f, 1f), Corner(r.right, r.top, -1f, 1f),
        Corner(r.right, r.bottom, -1f, -1f), Corner(r.left, r.bottom, 1f, -1f),
    )) {
        val x = cx - sx * o
        val y = cy - sy * o
        drawLine(white, Offset(x, y), Offset(x + sx * arm, y), s, StrokeCap.Square)
        drawLine(white, Offset(x, y), Offset(x, y + sy * arm), s, StrokeCap.Square)
    }
    // Edges: short bars at the middle of each side.
    val bar = minOf(EditorMetrics.edgeHandle.toPx(), r.width / 3, r.height / 3) / 2
    drawLine(white, Offset(r.center.x - bar, r.top - o), Offset(r.center.x + bar, r.top - o), s, StrokeCap.Round)
    drawLine(white, Offset(r.center.x - bar, r.bottom + o), Offset(r.center.x + bar, r.bottom + o), s, StrokeCap.Round)
    drawLine(white, Offset(r.left - o, r.center.y - bar), Offset(r.left - o, r.center.y + bar), s, StrokeCap.Round)
    drawLine(white, Offset(r.right + o, r.center.y - bar), Offset(r.right + o, r.center.y + bar), s, StrokeCap.Round)
}

private data class Corner(val x: Float, val y: Float, val sx: Float, val sy: Float)

/** Handles are too fine for TalkBack (5.12): tighter, wider and four moves, each one step from the rest pose. */
private fun cropActions(rest: CropPose?, uw: Int, uh: Int, w: Double, h: Double, enabled: Boolean, commit: (CropPose) -> Unit): List<CustomAccessibilityAction> {
    if (rest == null || !enabled) return emptyList()
    val fw = rest.frame.width * A11Y_STEP
    val fh = rest.frame.height * A11Y_STEP
    fun act(label: String, pose: () -> CropPose) = CustomAccessibilityAction(label) { commit(pose()); true }
    return listOf(
        act(EditorCopy.CROP_TIGHTER) { CropMath.zoom(rest, 1 + A11Y_STEP, uw, uh, w, h) },
        act(EditorCopy.CROP_WIDER) { CropMath.zoom(rest, 1 / (1 + A11Y_STEP), uw, uh, w, h) },
        // Moving the crop left shows more of the left: the photo moves right under the frame.
        act(EditorCopy.MOVE_LEFT) { CropMath.move(rest, fw, 0.0, uw, uh, w, h) },
        act(EditorCopy.MOVE_RIGHT) { CropMath.move(rest, -fw, 0.0, uw, uh, w, h) },
        act(EditorCopy.MOVE_UP) { CropMath.move(rest, 0.0, fh, uw, uh, w, h) },
        act(EditorCopy.MOVE_DOWN) { CropMath.move(rest, 0.0, -fh, uw, uh, w, h) },
    )
}

/**
 * Crop controls (5.12): the straighten value and ruler (-45 to 45 in half degrees, magnetic at 0), the aspect chips,
 * Rotate left, Flip horizontally and Reset.
 */
@Composable
internal fun CropControls(
    state: EditState,
    frame: SourceFrame,
    motion: CropMotion,
    onPending: (EditOp) -> Unit,
    onPush: (EditOp) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val g = state.geometry
    Column(modifier.controlsWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        ValueLabel(null, EditorCopy.degrees(g.straighten), active = g.straighten != 0f)
        RulerSlider(
            value = g.straighten,
            spec = RulerSpec.Straighten,
            unit = EditorMetrics.rulerDegree,
            label = EditorCopy.STRAIGHTEN,
            spoken = EditorCopy::degreesState,
            onChange = { onPending(EditOp.Straighten(it)) },
            onCommit = { onPush(EditOp.Straighten(it)) },
            enabled = enabled,
            modifier = Modifier.padding(horizontal = Spacing.m),
        )
        ChipRow {
            for (a in Aspect.entries) {
                EditorChip(
                    a.label,
                    selected = g.aspect == a,
                    enabled = enabled,
                    onClick = {
                        val (uw, uh) = GeometryMath.uprightSize(frame, g)
                        onPush(EditOp.Crop(GeometryMath.aspectCrop(a, uw, uh, g.crop), a))
                    },
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            ToolbarIconButton(ToolbarAction(EditorCopy.ROTATE_LEFT, Icons.AutoMirrored.Outlined.RotateLeft, {
                motion.expected = CropMove.TURN_LEFT
                onPush(EditOp.Rotate(-1))
            }, enabled = enabled))
            ToolbarIconButton(ToolbarAction(EditorCopy.FLIP, Icons.Outlined.Flip, {
                motion.expected = CropMove.FLIP
                onPush(EditOp.Flip)
            }, enabled = enabled))
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { onPush(EditOp.Reset(ResetScope.GEOMETRY)) }, enabled = enabled && g != Geometry()) { Text(dotCase(EditorCopy.RESET)) }
        }
    }
}

private const val DIM = 0.6f
private const val GRID = 0.55f
private const val BORDER = 0.85f
private const val QUARTER = 90f
private const val ROTATE_MS = 250
private const val A11Y_STEP = 0.1
