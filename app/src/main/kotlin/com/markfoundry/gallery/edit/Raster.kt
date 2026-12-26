package com.markfoundry.gallery.edit

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.channels.FileChannel

/**
 * Pixels as packed ARGB ints (0xAARRGGBB), row-major. Pure Kotlin, so every pixel operation runs on the
 * JVM in unit tests; Android code only converts to and from Bitmap at the edges.
 */
interface Raster {
    val width: Int
    val height: Int

    /** Packed ARGB at ([x], [y]); callers keep the coordinates inside the raster. */
    fun argb(x: Int, y: Int): Int
}

/** A raster held in one IntArray. Used for previews, thumbnails and tests. */
class IntRaster(override val width: Int, override val height: Int, val pixels: IntArray = IntArray(width * height)) : Raster {
    init {
        require(width > 0 && height > 0) { "IntRaster: empty size ${width}x$height" }
        require(pixels.size >= width * height) { "IntRaster: ${pixels.size} pixels for ${width}x$height" }
    }

    override fun argb(x: Int, y: Int): Int = pixels[y * width + x]
}

/**
 * A full-resolution source kept in a memory-mapped temporary file (4 bytes a pixel) instead of the Java
 * heap. The export decodes the original once, band by band, into this file and then samples it at random
 * (rotation and straighten need any source pixel for any output row). The OS pages it in and out; the
 * pages are file-backed and clean after writing, so they never count against the app's heap.
 */
class SpillRaster private constructor(
    override val width: Int,
    override val height: Int,
    private val file: File,
    private val raf: RandomAccessFile,
    private val buffer: IntBuffer,
) : Raster, Closeable {
    override fun argb(x: Int, y: Int): Int = buffer.get(y * width + x)

    /** Stores [count] full rows from [rows] (starting at [offset]) at row [y0]. Alpha is flattened onto white. */
    fun writeRows(y0: Int, rows: IntArray, offset: Int, count: Int) {
        require(y0 >= 0 && count >= 0 && y0 + count <= height) { "SpillRaster.writeRows: rows $y0+$count of $height" }
        var src = offset
        var dst = y0 * width
        repeat(count * width) {
            buffer.put(dst++, Pixels.flattenOnWhite(rows[src++]))
        }
    }

    override fun close() {
        try {
            raf.close()
        } catch (_: java.io.IOException) {
            // Closing a read-only use of a temp file: nothing to recover.
        }
        file.delete()
    }

    companion object {
        /** Bytes a [width] x [height] spill takes on disk. */
        fun bytesFor(width: Int, height: Int): Long = width.toLong() * height * 4

        /**
         * [reserve] sets the file's blocks aside (the phone's `posix_fallocate`) and throws an IOException when the disk cannot hold
         * them. Without it the file is sparse and a full disk shows up as SIGBUS, which kills the app, on the first write into a
         * mapped page. There is no default, so a caller cannot leave it out by accident (and this file stays free of Android classes).
         */
        fun create(file: File, width: Int, height: Int, reserve: (RandomAccessFile, Long) -> Unit): SpillRaster {
            require(width > 0 && height > 0) { "SpillRaster.create: empty size" }
            val size = bytesFor(width, height)
            require(size <= Int.MAX_VALUE) { "SpillRaster.create: ${width}x$height is too large to map" }
            file.parentFile?.mkdirs()
            val raf = RandomAccessFile(file, "rw")
            try {
                raf.setLength(size)
                reserve(raf, size)
                val mapped = raf.channel.map(FileChannel.MapMode.READ_WRITE, 0, size).order(ByteOrder.nativeOrder())
                return SpillRaster(width, height, file, raf, mapped.asIntBuffer())
            } catch (e: Exception) {
                raf.close()
                file.delete()
                throw e
            }
        }
    }
}

/** Channel helpers shared by the renderer, the encoder and the hashes. */
object Pixels {
    fun a(p: Int) = p ushr 24
    fun r(p: Int) = (p shr 16) and 0xFF
    fun g(p: Int) = (p shr 8) and 0xFF
    fun b(p: Int) = p and 0xFF

    fun argb(a: Int, r: Int, g: Int, b: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

    fun rgb(r: Int, g: Int, b: Int): Int = argb(255, r, g, b)

    fun clamp8(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

    /** 0..1 float to 0..255 with rounding. */
    fun to8(v: Float): Int = clamp8((v * 255f + 0.5f).toInt())

    /** JPEG has no alpha: transparent areas become white, like most viewers show them. */
    fun flattenOnWhite(p: Int): Int {
        val a = a(p)
        if (a == 255) return p
        val inv = 255 - a
        return rgb(
            (r(p) * a + 255 * inv + 127) / 255,
            (g(p) * a + 255 * inv + 127) / 255,
            (b(p) * a + 255 * inv + 127) / 255,
        )
    }

    /** Rec. 601 luma, 0..255. */
    fun luma(p: Int): Float = 0.299f * r(p) + 0.587f * g(p) + 0.114f * b(p)
}

/** Area-average (box) downscaling: each output pixel is the exact mean of the source area it covers. */
object Resample {
    /** Downscales [src] to [dw] x [dh]; both must be no larger than the source. Memory is O(dw). */
    fun downscale(src: Raster, dw: Int, dh: Int): IntRaster {
        require(dw in 1..src.width && dh in 1..src.height) { "Resample.downscale: ${src.width}x${src.height} -> ${dw}x$dh" }
        val out = IntRaster(dw, dh)
        if (dw == src.width && dh == src.height) {
            for (y in 0 until dh) for (x in 0 until dw) out.pixels[y * dw + x] = src.argb(x, y)
            return out
        }
        val cols = Spans.of(src.width, dw)
        val rows = Spans.of(src.height, dh)
        val rowAcc = FloatArray(dw * 4)
        val acc = FloatArray(dw * 4)
        for (oy in 0 until dh) {
            acc.fill(0f)
            rows.forEach(oy) { sy, wy ->
                rowAcc.fill(0f)
                for (ox in 0 until dw) {
                    var a = 0f; var r = 0f; var g = 0f; var b = 0f
                    cols.forEach(ox) { sx, wx ->
                        val p = src.argb(sx, sy)
                        a += Pixels.a(p) * wx; r += Pixels.r(p) * wx; g += Pixels.g(p) * wx; b += Pixels.b(p) * wx
                    }
                    val i = ox * 4
                    rowAcc[i] = a; rowAcc[i + 1] = r; rowAcc[i + 2] = g; rowAcc[i + 3] = b
                }
                for (i in acc.indices) acc[i] += rowAcc[i] * wy
            }
            for (ox in 0 until dw) {
                val i = ox * 4
                out.pixels[oy * dw + ox] = Pixels.argb(
                    Pixels.clamp8((acc[i] + 0.5f).toInt()), Pixels.clamp8((acc[i + 1] + 0.5f).toInt()),
                    Pixels.clamp8((acc[i + 2] + 0.5f).toInt()), Pixels.clamp8((acc[i + 3] + 0.5f).toInt()),
                )
            }
        }
        return out
    }

    /** Fits [w] x [h] inside [maxSide] keeping the aspect (never upscales, never below 1 px). */
    fun fit(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        val long = maxOf(w, h)
        if (long <= maxSide) return w to h
        val s = maxSide.toDouble() / long
        return maxOf(1, Math.round(w * s).toInt()) to maxOf(1, Math.round(h * s).toInt())
    }

    /** Area-average of a float plane (gray thumbnails for the hashes). */
    fun downscalePlane(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        require(dw in 1..sw && dh in 1..sh) { "Resample.downscalePlane: ${sw}x$sh -> ${dw}x$dh" }
        val cols = Spans.of(sw, dw)
        val rows = Spans.of(sh, dh)
        val out = FloatArray(dw * dh)
        for (oy in 0 until dh) for (ox in 0 until dw) {
            var s = 0f
            rows.forEach(oy) { sy, wy -> cols.forEach(ox) { sx, wx -> s += src[sy * sw + sx] * wx * wy } }
            out[oy * dw + ox] = s
        }
        return out
    }
}

/** For each output index, the source indices it covers and their weights (summing to 1). */
private class Spans(private val start: IntArray, private val end: IntArray, private val weights: Array<FloatArray>) {
    inline fun forEach(o: Int, f: (Int, Float) -> Unit) {
        val w = weights[o]
        for (s in start[o] until end[o]) f(s, w[s - start[o]])
    }

    companion object {
        fun of(srcSize: Int, dstSize: Int): Spans {
            val scale = srcSize.toDouble() / dstSize
            val start = IntArray(dstSize)
            val end = IntArray(dstSize)
            val weights = Array(dstSize) { o ->
                val a = o * scale
                val b = (o + 1) * scale
                val s0 = a.toInt()
                val s1 = minOf(srcSize, kotlin.math.ceil(b - 1e-9).toInt())
                start[o] = s0
                end[o] = maxOf(s0 + 1, s1)
                FloatArray(end[o] - s0) { k ->
                    val s = s0 + k
                    (minOf(b, s + 1.0) - maxOf(a, s.toDouble())).coerceAtLeast(0.0).div(scale).toFloat()
                }
            }
            return Spans(start, end, weights)
        }
    }
}
