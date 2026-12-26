package com.markfoundry.gallery.ml.cutout

import kotlin.math.floor
import kotlin.math.max

/**
 * Where a press landed on the photo, whatever its size: ([u], [v]) are fractions of its width and height, [slopOfLong] how far
 * from a subject a press still counts, as a share of the photo's long side (24 dp on the screen, measured on the photo).
 */
data class PressPoint(val u: Float, val v: Float, val slopOfLong: Float)

/** The matte of the picked part(s) only: the parts themselves, their small pockets closed, and a soft rim round them; every other part is gone. */
internal object PickedMatte {
    /** How many cells of the model's soft edge (the matte under 0.5 next to a picked part) are kept round it. Taste: one is a hard edge, three drifts into a neighbour. */
    const val RIM = 2

    /** [keep] says by label which parts are picked (index 0, the background, must be false). */
    fun of(matte: FloatArray, lab: Labeling, keep: BooleanArray): FloatArray {
        val w = lab.width
        val h = lab.height
        val pick = BooleanArray(matte.size) { keep[lab.labels[it]] }
        val filled = HoleFill.fill(pick, w, h)
        val rim = Morphology.dilate(filled, w, h, RIM)
        return FloatArray(matte.size) { i ->
            when {
                pick[i] -> matte[i]
                filled[i] -> 1f
                rim[i] && lab.labels[i] == 0 -> matte[i]
                else -> 0f
            }
        }
    }
}

/** A window onto [source]: the pixels of [rect] only. */
class CropSource(private val source: PixelSource, private val rect: PixelRect) : PixelSource {
    override val width: Int get() = rect.width
    override val height: Int get() = rect.height

    override fun readRows(firstRow: Int, rows: Int, into: IntArray) = source.readRect(rect.left, rect.top + firstRow, rect.width, rows, into)
}

/**
 * [inner] enlarged to [width] x [height] with bilinear interpolation (never shrunk). The model takes 320 x 320: a small crop made
 * to fill that by repeating pixels would show it blocks, so it is smoothed first.
 */
class UpscaledSource(private val inner: PixelSource, override val width: Int, override val height: Int) : PixelSource {
    private val x0 = IntArray(width)
    private val x1 = IntArray(width)
    private val fx = FloatArray(width)
    private val top = IntArray(inner.width)
    private val bottom = IntArray(inner.width)
    private var topRow = -1
    private var bottomRow = -1

    init {
        require(width >= inner.width && height >= inner.height) { "$width x $height is smaller than ${inner.width} x ${inner.height}" }
        for (x in 0 until width) {
            val p = ((x + 0.5) * inner.width / width - 0.5).coerceIn(0.0, (inner.width - 1).toDouble())
            val i = floor(p).toInt()
            x0[x] = i
            x1[x] = minOf(inner.width - 1, i + 1)
            fx[x] = (p - i).toFloat()
        }
    }

    private fun load(row: Int, into: IntArray) = inner.readRows(row, 1, into)

    override fun readRows(firstRow: Int, rows: Int, into: IntArray) {
        for (r in 0 until rows) {
            val p = ((firstRow + r + 0.5) * inner.height / height - 0.5).coerceIn(0.0, (inner.height - 1).toDouble())
            val j = floor(p).toInt()
            val j1 = minOf(inner.height - 1, j + 1)
            val fy = (p - j).toFloat()
            if (topRow != j) {
                load(j, top)
                topRow = j
            }
            if (bottomRow != j1) {
                load(j1, bottom)
                bottomRow = j1
            }
            val base = r * width
            for (x in 0 until width) {
                val a = x0[x]
                val b = x1[x]
                val f = fx[x]
                var out = 0
                for (shift in intArrayOf(24, 16, 8, 0)) {
                    val t = lerp(channel(top[a], shift), channel(top[b], shift), f)
                    val u = lerp(channel(bottom[a], shift), channel(bottom[b], shift), f)
                    out = out or (Math.round(lerp(t, u, fy)).coerceIn(0, 255) shl shift)
                }
                into[base + x] = out
            }
        }
    }

    private fun channel(argb: Int, shift: Int): Float = ((argb ushr shift) and 0xFF).toFloat()
    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

/**
 * The lift on top of the model: the whole-photo answer (pass 1, [matte]), which part a press means ([choose]), and that part again
 * from a crop of the photo (pass 2, [subject]) when that is worth it and can be trusted. Pure but for the model it is given, so the
 * rules are tested on the JVM with a fake one.
 */
class SubjectEngine(private val model: MatteModel) {
    private val engine = CutoutEngine(model)

    /** Pass 1: the model on the whole photo. */
    fun matte(source: PixelSource, cancelled: () -> Boolean = Matte.NEVER, onStage: (CutoutStage) -> Unit = {}): CutoutResult = engine.run(source, cancelled, onStage)

    /** The Cut out screen's default: every part that is not a speck, with its pockets closed. Unchanged when nothing is big enough. */
    fun whole(pass1: CutoutResult): CutoutResult {
        val keep = SubjectPicker.keepers(pass1.labeling)
        if (keep.none { it }) return pass1
        return pass1.withLayers(listOf(MatteLayer(0f, 0f, 1f, 1f, PickedMatte.of(pass1.matte, pass1.labeling, keep))))
    }

    /** The part of [pass1] under [press], or the biggest one without a press (what "Lift subject" does for a screen reader); null when there is none. */
    fun choose(pass1: CutoutResult, press: PressPoint?): Int? {
        val lab = pass1.labeling
        if (press == null) return SubjectPicker.largest(lab)
        val grid = CutoutSizing.MODEL_SIZE
        val long = max(pass1.width, pass1.height).toFloat()
        return SubjectPicker.choose(
            lab,
            press.u * grid,
            press.v * grid,
            cellW = pass1.width / long / grid,
            cellH = pass1.height / long / grid,
            slop = press.slopOfLong,
        )
    }

    /**
     * Part [label] of [pass1] as a subject of its own, seen in [source] (the photo at the size the lift works at). Pass 2 runs the
     * model again on a crop of [source] around the part, unless the crop is nearly the whole photo; its answer replaces pass 1's
     * inside the crop only if its biggest part matches the picked one ([Pass2Gate]), and then only that part is kept.
     */
    fun subject(pass1: CutoutResult, label: Int, source: PixelSource, cancelled: () -> Boolean = Matte.NEVER): CutoutResult {
        val grid = CutoutSizing.MODEL_SIZE
        val lab = pass1.labeling
        val keep = BooleanArray(lab.count + 1).also { it[label] = true }
        val first = listOf(MatteLayer(0f, 0f, 1f, 1f, PickedMatte.of(pass1.matte, lab, keep)))
        val crop = CropPlan.around(lab.box(label), grid, source.width, source.height)
        if (!CropPlan.worthIt(crop, source.width, source.height)) return pass1.withLayers(first)
        val window = CropSource(source, crop)
        val input = if (crop.width < grid || crop.height < grid) UpscaledSource(window, max(crop.width, grid), max(crop.height, grid)) else window
        val second = engine.run(input, cancelled)
        val verdict = Pass2Gate.judge(lab.maskOf(label), grid, source.width, source.height, crop, second.matte, grid)
        if (!verdict.accepted) return pass1.withLayers(first)
        val only = BooleanArray(verdict.labeling.count + 1).also { it[verdict.label] = true }
        val refined = MatteLayer(
            crop.left.toFloat() / source.width,
            crop.top.toFloat() / source.height,
            crop.right.toFloat() / source.width,
            crop.bottom.toFloat() / source.height,
            PickedMatte.of(second.matte, verdict.labeling, only),
        )
        return pass1.withLayers(first + refined)
    }
}
