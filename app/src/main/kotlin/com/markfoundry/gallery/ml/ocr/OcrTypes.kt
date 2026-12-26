package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.Pt
import kotlin.math.hypot

/** A four-cornered box, clockwise from the top left as the text reads (PaddleOCR's order). Pixels, or 0..1 of the image when normalised. */
data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt) {
    val points: List<Pt> get() = listOf(tl, tr, br, bl)

    val centre: Pt get() = Pt((tl.x + tr.x + br.x + bl.x) / 4f, (tl.y + tr.y + br.y + bl.y) / 4f)

    /** Along the text: the longer of the top and bottom edges. */
    val width: Float get() = maxOf(dist(tl, tr), dist(bl, br))

    /** Across the text: the longer of the left and right edges. */
    val height: Float get() = maxOf(dist(tl, bl), dist(tr, br))

    fun scaled(sx: Float, sy: Float) = Quad(tl.scaled(sx, sy), tr.scaled(sx, sy), br.scaled(sx, sy), bl.scaled(sx, sy))

    /** Whether (x, y) is inside the box (it is convex, so one side of every edge). */
    fun contains(x: Float, y: Float): Boolean {
        var positive = false
        var negative = false
        val p = points
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            if (cross > 0f) positive = true else if (cross < 0f) negative = true
            if (positive && negative) return false
        }
        return true
    }

    /** The box with every side moved [by] outwards along its own edges (for drawing: a detector box hugs the glyphs). */
    fun grown(by: Float): Quad {
        val u = unit(tl, tr, 1f, 0f)
        val v = unit(tl, bl, 0f, 1f)
        fun at(p: Pt, su: Float, sv: Float) = Pt(p.x + su * by * u.x + sv * by * v.x, p.y + su * by * u.y + sv * by * v.y)
        return Quad(at(tl, -1f, -1f), at(tr, 1f, -1f), at(br, 1f, 1f), at(bl, -1f, 1f))
    }

    private fun unit(a: Pt, b: Pt, fx: Float, fy: Float): Pt {
        val d = dist(a, b)
        return if (d == 0f) Pt(fx, fy) else Pt((b.x - a.x) / d, (b.y - a.y) / d)
    }

    /** How far (x, y) is from the box: 0 inside, else the gap to the nearest edge. */
    fun distanceTo(x: Float, y: Float): Float {
        if (contains(x, y)) return 0f
        val p = points
        var best = Float.MAX_VALUE
        for (i in p.indices) best = minOf(best, segmentDistance(p[i], p[(i + 1) % p.size], x, y))
        return best
    }

    private fun segmentDistance(a: Pt, b: Pt, x: Float, y: Float): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((x - a.x) * dx + (y - a.y) * dy) / len2).coerceIn(0f, 1f)
        return hypot(x - (a.x + t * dx), y - (a.y + t * dy))
    }

    private fun Pt.scaled(sx: Float, sy: Float) = Pt(x * sx, y * sy)

    private fun dist(a: Pt, b: Pt) = hypot(b.x - a.x, b.y - a.y)
}

/** One line of text: what it says, where it is (normalised to the photo), and how sure the recogniser was (0..1). */
data class OcrLine(val text: String, val quad: Quad, val score: Float)

/** The lines found in a photo, in reading order. */
class OcrResult(val lines: List<OcrLine>) {
    /** All the text, a line to a row. */
    val text: String get() = lines.joinToString("\n") { it.text }

    val isEmpty: Boolean get() = lines.isEmpty()
}

/** Reads the text in a photo. Android: [OcrEngine] over ONNX Runtime; tests: fakes. */
interface TextRecognizer : AutoCloseable {
    /** The lines in [image], or null when [cancelled] became true before the work was done (a swipe, a stopped pass). */
    fun recognize(image: ArgbImage, cancelled: () -> Boolean = { false }): OcrResult?
}

/**
 * Every Live Text constant that decides what is found or how long it takes, in one place. PP-OCRv4's own defaults where
 * there is one (docs/LIVE-TEXT.md); all of them UNVERIFIED on real photos until the phone has run them.
 */
object OcrTuning {
    /** The detector sees the photo shrunk to at most this long side (PaddleOCR `limit_side_len`, type max). */
    const val DET_MAX_SIDE = 960

    /** A photo is decoded to this long side: the detector gets it shrunk, the recogniser crops from it at full size. */
    const val DECODE_LONG_SIDE = 1600

    /** Pixels above this are text (DB `thresh`). */
    const val DET_THRESHOLD = 0.3f

    /** A box whose mean probability is under this is dropped (DB `box_thresh`). */
    const val BOX_THRESHOLD = 0.6f

    /** How far boxes are grown: distance = area * ratio / perimeter (DB `unclip_ratio`). */
    const val UNCLIP_RATIO = 1.5f

    /** Boxes with a side shorter than this are noise (DB `min_size`). */
    const val MIN_BOX_SIDE = 3

    /** At most this many boxes are read (PaddleOCR's `max_candidates` is 1000; a photo of a page has about 60 lines). */
    const val MAX_LINES = 300

    /** The recogniser's confidence under which a line is not kept or indexed (RapidOCR's `text_score`). */
    const val MIN_LINE_SCORE = 0.5f

    /** The models are closed this long after the last use. */
    const val SESSION_KEEP_MS = 60_000L

    /** A session opened less than this long ago is not closed for a pause or a memory trim (a phone at its memory line would reopen it every few seconds). */
    const val SESSION_MIN_OPEN_MS = 60_000L
}
