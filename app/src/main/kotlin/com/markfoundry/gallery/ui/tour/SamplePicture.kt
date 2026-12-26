package com.markfoundry.gallery.ui.tour

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlin.math.max

/**
 * The picture the tour plays on and the setup art shows: a hillside with a walking person, drawn here from a few shapes. It is
 * not a file, needs no model and is never one of the person's photos (a lift demo that opened a real photo would send the
 * person's pictures through a feature they have not agreed to yet). Its units are 90 wide by 120 high; drawn "slice", it fills
 * any box and crops the sides, like a photo does.
 *
 * The background and the subject are separate so the lift can pull one away from the other.
 */
internal object SamplePicture {
    const val WIDTH = 90f
    const val HEIGHT = 120f

    private val sky = listOf(Color(0xFF8CC7E8), Color(0xFFF6E3C2))
    private val sun = Color(0xFFFFF6D8)
    private val far = Color(0xFF6C8FB0)
    private val near = Color(0xFF3F7A5A)
    private val nearest = Color(0xFF2C5A43)
    private val trousers = Color(0xFF2B2D42)
    private val sleeves = Color(0xFFC5502E)
    private val coat = Color(0xFFD9603B)
    private val skin = Color(0xFFD9A47B)
    private val hair = Color(0xFF2B211C)

    private fun path(svg: String): Path = PathParser().parsePathString(svg).toPath()

    private val mountain by lazy { path("M0 70L20 46 34 62 52 38 90 76V120H0Z") }
    private val hill by lazy { path("M0 86Q30 74 55 84T90 80V120H0Z") }
    private val ground by lazy { path("M0 100Q40 92 90 102V120H0Z") }
    private val torso by lazy { path("M31 67q0-10 11.5-10T54 67v22q0 3-3 3H34q-3 0-3-3z") }
    private val hairCap by lazy { path("M34 45a8.5 9 0 0 1 17 0c-2-4.5-5-6-8.5-6s-6.5 1.5-8.5 6z") }

    private fun bar(x: Float, y: Float, w: Float, h: Float, r: Float) = Path().apply { addRoundRect(RoundRect(x, y, x + w, y + h, CornerRadius(r))) }

    private val legs by lazy { listOf(bar(35f, 86f, 6.5f, 26f, 3f), bar(43.5f, 86f, 6.5f, 26f, 3f)) }
    private val arms by lazy { listOf(bar(26.5f, 62f, 6.5f, 22f, 3.2f), bar(52f, 62f, 6.5f, 22f, 3.2f)) }
    private val neck by lazy { bar(39.5f, 50f, 6f, 9f, 0f) }
    private val head by lazy { Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(42.5f, 45f), 8.5f)) } }

    /** Everything the person is made of as one outline: the shape the lift outlines, clips its sheen to and draws apart. */
    val silhouette: Path by lazy {
        (legs + arms + listOf(torso, neck, head)).reduce { a, b -> Path().apply { op(a, b, PathOperation.Union) } }
    }

    /** Maps this picture's units to a box of [size] pixels, "slice": the picture fills the box and the longer side is cropped. */
    private inline fun DrawScope.fitted(block: DrawScope.() -> Unit) {
        val scale = max(size.width / WIDTH, size.height / HEIGHT)
        val dx = (size.width - WIDTH * scale) / 2
        val dy = (size.height - HEIGHT * scale) / 2
        withTransform({
            translate(dx, dy)
            scale(scale, scale, pivot = Offset.Zero)
        }) { block() }
    }

    fun DrawScope.drawBackground() {
        drawRect(Brush.verticalGradient(sky), size = size)
        fitted {
            drawCircle(sun, radius = 8f, center = Offset(68f, 24f))
            drawPath(mountain, far)
            drawPath(hill, near)
            drawPath(ground, nearest)
        }
    }

    fun DrawScope.drawSubject(tint: Color? = null) {
        fitted {
            fun fill(p: Path, c: Color) = drawPath(p, tint ?: c)
            legs.forEach { fill(it, trousers) }
            arms.forEach { fill(it, sleeves) }
            fill(torso, coat)
            fill(neck, skin)
            fill(head, skin)
            fill(hairCap, hair)
        }
    }

    /** A line round the person, drawn over them: the outline a lift shows. [stroke] is in picture units. */
    fun DrawScope.drawOutline(color: Color, stroke: Float) {
        fitted { drawPath(silhouette, color, style = Stroke(width = stroke)) }
    }

    /** A bright diagonal band across the person only, [x] units from the left of the picture (the sheen of a lift). */
    fun DrawScope.drawSheen(x: Float, color: Color, width: Float = 16f) {
        fitted {
            clipPathCompat(silhouette) {
                val band = Path().apply {
                    moveTo(x, -10f)
                    lineTo(x + width, -10f)
                    lineTo(x + width - 22f, HEIGHT + 10f)
                    lineTo(x - 22f, HEIGHT + 10f)
                    close()
                }
                drawPath(band, color)
            }
        }
    }

    private inline fun DrawScope.clipPathCompat(path: Path, block: DrawScope.() -> Unit) {
        withTransform({ clipPath(path) }) { block() }
    }

    /** Where the person's box sits in the picture, for putting things beside it (the actions of a lift). */
    val subjectBottom: Float = 112f
}

/** The background of the sample picture, filling its box. Decorative. */
@Composable
internal fun SampleBackground(modifier: Modifier = Modifier) {
    Canvas(modifier.clearAndSetSemantics {}) { with(SamplePicture) { drawBackground() } }
}

/** The person of the sample picture alone, on nothing, filling the same box as [SampleBackground] so the two line up. Decorative. */
@Composable
internal fun SampleSubject(modifier: Modifier = Modifier, outline: Color? = null, tint: Color? = null) {
    val stroke = remember { 1.2f }
    Canvas(modifier.clearAndSetSemantics {}) {
        with(SamplePicture) {
            drawSubject(tint)
            if (outline != null) drawOutline(outline, stroke)
        }
    }
}

/** The whole sample picture, background and person, filling its box. Decorative. */
@Composable
internal fun SamplePictureFull(modifier: Modifier = Modifier) {
    Canvas(modifier.clearAndSetSemantics {}) {
        with(SamplePicture) {
            drawBackground()
            drawSubject()
        }
    }
}
