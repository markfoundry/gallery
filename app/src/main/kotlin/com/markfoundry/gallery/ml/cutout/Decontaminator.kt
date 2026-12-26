package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Takes the old background out of the edge colours. A pixel on the edge is a mix of the subject and what was behind it, so
 * cut out and laid on another colour it keeps a rim of the old one (the green line round a dark shape in docs/CUTOUT.md).
 * The colour the subject itself has there is estimated from its neighbours, weighted by their alpha: F = blur(I * alpha) / blur(alpha)
 * (the "blur fusion" foreground estimate), and an edge pixel (alpha from [Compositing.MIN_ALPHA] to [EDGE_MAX], just under where the trimap's sure foreground starts) is given F in place of
 * its own colour (also the pixels a soft edge laid over the background: the weights are the matte before it). Pixels that are sure foreground keep theirs, and pixels under [Compositing.MIN_ALPHA] are never touched here (they
 * are written as 0 later, so no colour of the background is under them).
 *
 * Streams: rows are asked for in order (any other order works too, it rebuilds), and what is held is the column sums of one window of
 * rows and a ring of those rows, so a 12 MP photo costs a few hundred KB, not a plane per channel.
 */
class Decontaminator(
    private val source: PixelSource,
    /** What is the subject (0 to 255 per pixel): the weights of the average. The matte before the soft edge, so pixels the blur laid over the background do not count as subject. */
    private val subject: ByteArray,
    /** What is shown (0 to 255): the pixels that are partly visible are the ones that get the estimate. The same array as [subject] when the edge is not softened. */
    private val alpha: ByteArray,
    private val radius: Int = radius(source.width, source.height),
) {
    private val w = source.width
    private val h = source.height
    private val colA = IntArray(w)
    private val colR = IntArray(w)
    private val colG = IntArray(w)
    private val colB = IntArray(w)
    private val ring = Array(2 * radius + 2) { IntArray(w) }
    private var windowY = Int.MIN_VALUE

    init {
        require(alpha.size == w * h && subject.size == w * h) { "alpha has ${alpha.size} and subject ${subject.size} pixels, the photo ${w * h}" }
    }

    /** Replaces the colour of the edge pixels of row [y] in [row] (that row of the photo, straight ARGB) with the subject's own colour estimated from round them. Alpha bits are left alone. */
    fun apply(y: Int, row: IntArray) {
        val base = y * w
        var any = false
        for (x in 0 until w) {
            if (isEdge(alpha[base + x].toInt() and 0xFF)) {
                any = true
                break
            }
        }
        if (!any) return
        moveTo(y)
        var sA = 0L
        var sR = 0L
        var sG = 0L
        var sB = 0L
        for (x in 0..minOf(w - 1, radius)) {
            sA += colA[x]
            sR += colR[x]
            sG += colG[x]
            sB += colB[x]
        }
        for (x in 0 until w) {
            if (sA > 0 && isEdge(alpha[base + x].toInt() and 0xFF)) {
                // Each sum is alpha (0 to 255) times a channel (0 to 255), so dividing by the alpha sum leaves 0 to 255.
                val r = (sR.toDouble() / sA).roundToInt().coerceIn(0, 255)
                val g = (sG.toDouble() / sA).roundToInt().coerceIn(0, 255)
                val b = (sB.toDouble() / sA).roundToInt().coerceIn(0, 255)
                row[x] = (row[x] and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
            }
            val enter = x + radius + 1
            val leave = x - radius
            if (enter < w) {
                sA += colA[enter]
                sR += colR[enter]
                sG += colG[enter]
                sB += colB[enter]
            }
            if (leave >= 0) {
                sA -= colA[leave]
                sR -= colR[leave]
                sG -= colG[leave]
                sB -= colB[leave]
            }
        }
    }

    private fun moveTo(y: Int) {
        when (windowY) {
            y -> return
            y - 1 -> {
                if (y + radius < h) addRow(y + radius, +1)
                if (y - radius - 1 >= 0) addRow(y - radius - 1, -1)
            }
            else -> {
                java.util.Arrays.fill(colA, 0)
                java.util.Arrays.fill(colR, 0)
                java.util.Arrays.fill(colG, 0)
                java.util.Arrays.fill(colB, 0)
                for (r in max(0, y - radius)..minOf(h - 1, y + radius)) addRow(r, +1)
            }
        }
        windowY = y
    }

    /** Adds ([sign] = 1) or takes out (-1) photo row [r] of the column sums; the row's pixels are kept in the ring while it is in the window. */
    private fun addRow(r: Int, sign: Int) {
        val pixels = ring[r % ring.size]
        if (sign > 0) source.readRows(r, 1, pixels)
        val base = r * w
        for (x in 0 until w) {
            val a = subject[base + x].toInt() and 0xFF
            // Under MIN_ALPHA a pixel is written as (0, 0, 0, 0): it is not subject, so its colour must not reach a neighbour's estimate.
            if (a < Compositing.MIN_ALPHA) continue
            val c = pixels[x]
            colA[x] += sign * a
            colR[x] += sign * a * ((c shr 16) and 0xFF)
            colG[x] += sign * a * ((c shr 8) and 0xFF)
            colB[x] += sign * a * (c and 0xFF)
        }
    }

    companion object {
        /**
         * A pixel above this alpha is taken as the subject's own colour and left alone: one below where the trimap's sure foreground
         * starts ([Trimap.SURE_FOREGROUND_BYTE], 243), so the inside of the subject is never averaged with its neighbours (a window of
         * 0.5% of the long side would blur it). The edge pixels the refine decides are above this only a pixel or two from the edge.
         */
        val EDGE_MAX: Int = Trimap.SURE_FOREGROUND_BYTE - 1

        /** The window's radius as a share of the long side (0.5%, at least 2 px): wide enough to reach the subject's own colour past the soft edge. Taste. */
        const val RADIUS_SHARE = 0.005f

        fun radius(w: Int, h: Int): Int = max(2, (max(w, h) * RADIUS_SHARE).roundToInt())

        fun isEdge(alpha: Int): Boolean = alpha >= Compositing.MIN_ALPHA && alpha <= EDGE_MAX
    }
}
