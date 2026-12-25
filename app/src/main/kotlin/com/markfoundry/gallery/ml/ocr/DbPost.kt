package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.Pt
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** DB post-processing numbers; the defaults are PaddleOCR's ([OcrTuning]). */
data class DbParams(
    val thresh: Float = OcrTuning.DET_THRESHOLD,
    val boxThresh: Float = OcrTuning.BOX_THRESHOLD,
    val unclip: Float = OcrTuning.UNCLIP_RATIO,
    val minSize: Int = OcrTuning.MIN_BOX_SIDE,
    val maxCandidates: Int = 1000,
)

/** One text box in the pixels of the image it was mapped to, and its mean probability. */
class DetBox(val quad: Quad, val score: Float)

/**
 * Turns the detector's probability map into text boxes, as PaddleOCR's `DBPostProcess` does (`score_mode` fast, no
 * dilation), without OpenCV:
 *  1. pixels above [DbParams.thresh] are text; 8-connected blobs are the candidates (what `findContours` outlines);
 *  2. each blob's minimum-area rectangle ([Geometry.minAreaRect] of the blob's hull); a short side under `minSize` drops it;
 *  3. its score is the mean probability inside the rectangle; under `boxThresh` drops it;
 *  4. the rectangle is grown by `area * unclip / perimeter` on every side (what pyclipper's offset then the rectangle
 *     round it gives); a short side under `minSize + 2` drops it;
 *  5. corners are ordered, scaled to the destination size and clipped to it; boxes 3 px or less across are dropped.
 */
object DbPost {
    fun boxes(prob: FloatArray, width: Int, height: Int, destWidth: Int, destHeight: Int, params: DbParams = DbParams()): List<DetBox> {
        require(prob.size >= width * height) { "DbPost: ${prob.size} values for a ${width}x$height map" }
        val total = width * height
        val text = BooleanArray(total) { prob[it] > params.thresh }
        val queue = IntArray(total)
        val sx = destWidth.toFloat() / width
        val sy = destHeight.toFloat() / height
        val out = ArrayList<DetBox>()
        var candidates = 0
        for (start in 0 until total) {
            if (!text[start]) continue
            // Breadth first over the 8 neighbours; the queue ends up holding the blob's pixels.
            var head = 0
            var tail = 0
            queue[tail++] = start
            text[start] = false
            while (head < tail) {
                val i = queue[head++]
                val x = i % width
                val y = i / width
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val n = ny * width + nx
                        if (text[n]) {
                            text[n] = false
                            queue[tail++] = n
                        }
                    }
                }
            }
            if (tail < MIN_PIXELS) continue
            if (++candidates > params.maxCandidates) break
            box(prob, width, height, queue, tail, params)?.let { (quad, score) ->
                val mapped = Quad(
                    clip(quad.tl, sx, sy, destWidth, destHeight), clip(quad.tr, sx, sy, destWidth, destHeight),
                    clip(quad.br, sx, sy, destWidth, destHeight), clip(quad.bl, sx, sy, destWidth, destHeight),
                )
                if (mapped.width > 3f && mapped.height > 3f) out += DetBox(mapped, score)
            }
        }
        return out
    }

    /** Fewer pixels than this cannot make a rectangle three pixels across (the blob must be connected). */
    private const val MIN_PIXELS = 8

    private fun box(prob: FloatArray, width: Int, height: Int, pixels: IntArray, count: Int, params: DbParams): Pair<Quad, Float>? {
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
        for (k in 0 until count) {
            val y = pixels[k] / width
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val rows = maxY - minY + 1
        val rowMin = IntArray(rows) { Int.MAX_VALUE }
        val rowMax = IntArray(rows) { Int.MIN_VALUE }
        for (k in 0 until count) {
            val x = pixels[k] % width
            val r = pixels[k] / width - minY
            if (x < rowMin[r]) rowMin[r] = x
            if (x > rowMax[r]) rowMax[r] = x
        }
        // A blob's hull is made by the left and right end of each row.
        val ends = ArrayList<Pt>(rows * 2)
        for (r in 0 until rows) {
            ends += Pt(rowMin[r].toFloat(), (minY + r).toFloat())
            if (rowMax[r] != rowMin[r]) ends += Pt(rowMax[r].toFloat(), (minY + r).toFloat())
        }
        val rect = Geometry.minAreaRect(ends)
        if (rect.shortSide < params.minSize) return null
        val score = meanInside(prob, width, height, rect)
        if (score < params.boxThresh) return null
        val perimeter = 2f * (rect.width + rect.height)
        if (perimeter <= 0f) return null
        val d = rect.width * rect.height * params.unclip / perimeter
        val grown = Geometry.MinRect(rect.centre, rect.ux, rect.uy, rect.width + 2f * d, rect.height + 2f * d)
        if (grown.shortSide < params.minSize + 2) return null
        return Geometry.orderCorners(grown.corners()) to score
    }

    /** Mean probability of the pixels whose centre is inside [rect] (half a pixel of slack, as a filled polygon covers its edge). */
    private fun meanInside(prob: FloatArray, width: Int, height: Int, rect: Geometry.MinRect): Float {
        val corners = rect.corners()
        val x0 = max(0, floor(corners.minOf { it.x }).toInt() - 1)
        val x1 = min(width - 1, ceil(corners.maxOf { it.x }).toInt() + 1)
        val y0 = max(0, floor(corners.minOf { it.y }).toInt() - 1)
        val y1 = min(height - 1, ceil(corners.maxOf { it.y }).toInt() + 1)
        val hw = rect.width / 2f + 0.5f
        val hh = rect.height / 2f + 0.5f
        var sum = 0.0
        var n = 0
        for (y in y0..y1) for (x in x0..x1) {
            val dx = x - rect.centre.x
            val dy = y - rect.centre.y
            val u = dx * rect.ux + dy * rect.uy
            val v = -dx * rect.uy + dy * rect.ux
            if (u >= -hw && u <= hw && v >= -hh && v <= hh) {
                sum += prob[y * width + x]
                n++
            }
        }
        return if (n == 0) 0f else (sum / n).toFloat()
    }

    private fun clip(p: Pt, sx: Float, sy: Float, w: Int, h: Int) = Pt((p.x * sx).coerceIn(0f, w.toFloat()), (p.y * sy).coerceIn(0f, h.toFloat()))
}
