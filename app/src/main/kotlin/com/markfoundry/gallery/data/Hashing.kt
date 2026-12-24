package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.BlurScore
import com.markfoundry.gallery.edit.Pixels
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.edit.Resample
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/** What the cleanup tools know about one photo's pixels. */
data class Perceptual(val dHash: Long, val pHash: Long, val blur: Float, val detail: Float)

/**
 * Content hashes for the cleanup tools. Pure Kotlin: the Android side only opens streams and thumbnails.
 * - [sha256]: exact duplicates (byte-identical files), streamed in 64 KB reads.
 * - [dHash] and [pHash]: 64-bit perceptual hashes from one 32 x 32 grayscale thumbnail. Both survive
 *   resizing and recompression; neither is rotation-invariant (a rotated copy is a different picture).
 */
object Hashing {
    const val THUMB = 32

    fun sha256(input: InputStream): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return md.digest()
    }

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX[v ushr 4]).append(HEX[v and 0xF])
        }
    }

    /** [src] squashed to [size] x [size] (aspect ignored) as luma 0..255. */
    fun gray(src: Raster, size: Int = THUMB): FloatArray {
        val small = Resample.downscale(src, minOf(size, src.width), minOf(size, src.height))
        val plane = FloatArray(small.width * small.height) { Pixels.luma(small.pixels[it]) }
        if (small.width == size && small.height == size) return plane
        // Tiny sources: stretch by nearest neighbour so the hash input is always size x size.
        return FloatArray(size * size) { i ->
            val x = (i % size) * small.width / size
            val y = (i / size) * small.height / size
            plane[y * small.width + x]
        }
    }

    /** Difference hash: 9 x 8 cells, one bit per "left brighter than right" neighbour pair. */
    fun dHash(gray32: FloatArray): Long {
        val cells = Resample.downscalePlane(gray32, THUMB, THUMB, 9, 8)
        var h = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            h = h shl 1
            if (cells[y * 9 + x] > cells[y * 9 + x + 1]) h = h or 1
        }
        return h
    }

    /** DCT hash: the 8 x 8 lowest frequencies of a 32 x 32 DCT, one bit per "above the median" (DC excluded from the median). */
    fun pHash(gray32: FloatArray): Long {
        val n = THUMB
        val tmp = FloatArray(n * 8)
        // Rows: only the first 8 frequencies are needed.
        for (y in 0 until n) for (u in 0 until 8) {
            var s = 0.0
            for (x in 0 until n) s += gray32[y * n + x] * COS[u * n + x]
            tmp[y * 8 + u] = s.toFloat()
        }
        val coef = FloatArray(64)
        for (u in 0 until 8) for (v in 0 until 8) {
            var s = 0.0
            for (y in 0 until n) s += tmp[y * 8 + u] * COS[v * n + y]
            coef[v * 8 + u] = s.toFloat()
        }
        val median = coef.copyOfRange(1, 64).sorted()[31]
        var h = 0L
        for (i in 0 until 64) {
            h = h shl 1
            if (coef[i] > median) h = h or 1
        }
        return h
    }

    fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Both hashes and the blur score from one thumbnail (any size; about 256 px is plenty). */
    fun perceptual(thumb: Raster): Perceptual {
        val g = gray(thumb)
        val (bw, bh, plane) = BlurScore.grayPlane(thumb)
        return Perceptual(dHash(g), pHash(g), BlurScore.score(plane, bw, bh), BlurScore.detail(plane))
    }

    private val COS = FloatArray(8 * THUMB) { i ->
        val u = i / THUMB
        val x = i % THUMB
        (cos((2 * x + 1) * u * PI / (2 * THUMB)) * (if (u == 0) sqrt(1.0 / THUMB) else sqrt(2.0 / THUMB))).toFloat()
    }

    private const val HEX = "0123456789abcdef"
}
