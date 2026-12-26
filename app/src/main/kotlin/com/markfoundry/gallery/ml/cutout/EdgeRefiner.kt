package com.markfoundry.gallery.ml.cutout

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Makes the matte's edge follow the photo's. The model's answer is a 320 x 320 grid stretched over the photo, so its edge is soft
 * and can sit a few pixels off; here the edge band ([Trimap]) is filtered against the photo's colours ([GuidedFilter]) and
 * pulled apart with a smoothstep ([EdgeCurve]). Pixels outside the band are not filtered: sure background becomes 0 (it
 * would otherwise keep the model's faint haze, alpha up to about 12) and sure foreground stays as the model gave it.
 *
 * The filter runs on square tiles with a halo, only on tiles that hold some of the band, so its memory is one tile's scratch
 * whatever the photo's size (a 12 MP export needs no more than a preview) and its time follows the length of the edge.
 */
object EdgeRefiner {
    /** The filter's window radius as a share of the long side: the owner's 0.4%. */
    const val RADIUS_SHARE = 0.004f

    /** The filter's eps for a 0 to 1 colour: the owner's 1e-3 (colour steps under about 8 of 255 do not count as an edge). */
    const val EPS = 1e-3f

    /** Tile edge in pixels: taste, small enough that the scratch stays a few MB and few tiles are wasted on the band's edge. */
    const val TILE = 192

    fun radius(w: Int, h: Int): Int = max(1, (max(w, h) * RADIUS_SHARE).roundToInt())

    /** The trimap of a [w] x [h] alpha, made on a grid of at most the preview's size and read back by nearest pixel. */
    class Bands(val grid: ByteArray, val gw: Int, val gh: Int, val w: Int, val h: Int) {
        fun at(x: Int, y: Int): Byte = grid[(y.toLong() * gh / h).toInt() * gw + (x.toLong() * gw / w).toInt()]

        fun anyUnknown(x0: Int, y0: Int, x1: Int, y1: Int): Boolean {
            val gx0 = (x0.toLong() * gw / w).toInt()
            val gx1 = min(gw - 1, ((x1 - 1).toLong() * gw / w).toInt())
            val gy0 = (y0.toLong() * gh / h).toInt()
            val gy1 = min(gh - 1, ((y1 - 1).toLong() * gh / h).toInt())
            for (y in gy0..gy1) for (x in gx0..gx1) if (grid[y * gw + x] == Trimap.UNKNOWN) return true
            return false
        }
    }

    fun bands(coarse: ByteArray, w: Int, h: Int, cancelled: () -> Boolean = Matte.NEVER): Bands {
        val size = CutoutSizing.fitLongSide(w, h, CutoutSizing.PREVIEW_MAX_SIDE)
        val small = if (size.width == w && size.height == h) {
            coarse
        } else {
            ByteArray(size.width * size.height) { coarse[(((it / size.width).toLong() * h / size.height) * w + (it % size.width).toLong() * w / size.width).toInt()] }
        }
        return Bands(Trimap.build(small, size.width, size.height, cancelled = cancelled), size.width, size.height, w, h)
    }

    /**
     * The refined alpha for [coarse] (0 to 255, the size of [source]). A new array; [coarse] is not changed.
     * [cancelled] is looked at before every tile. [tile] is the tile edge (the tests make one tile of the whole photo to check that tiling changes nothing).
     */
    fun refine(source: PixelSource, coarse: ByteArray, cancelled: () -> Boolean = Matte.NEVER, tile: Int = TILE): ByteArray {
        val w = source.width
        val h = source.height
        require(coarse.size == w * h) { "alpha has ${coarse.size} pixels, the photo ${w * h}" }
        throwIfCancelled(cancelled)
        val bands = bands(coarse, w, h, cancelled)
        val out = ByteArray(coarse.size)
        for (y in 0 until h) {
            if (y % 64 == 0) throwIfCancelled(cancelled)
            val base = y * w
            for (x in 0 until w) out[base + x] = if (bands.at(x, y) == Trimap.BACKGROUND) 0 else coarse[base + x]
        }
        val r = radius(w, h)
        val halo = 2 * r + 1
        val gf = GuidedFilter(min(w, tile + 2 * halo), min(h, tile + 2 * halo), r)
        val cap = min(w, tile + 2 * halo) * min(h, tile + 2 * halo)
        val px = IntArray(cap)
        val pr = FloatArray(cap)
        val pg = FloatArray(cap)
        val pb = FloatArray(cap)
        val pp = FloatArray(cap)
        val q = FloatArray(cap)
        for (ty in 0 until h step tile) {
            for (tx in 0 until w step tile) {
                throwIfCancelled(cancelled)
                val x1 = min(w, tx + tile)
                val y1 = min(h, ty + tile)
                if (!bands.anyUnknown(tx, ty, x1, y1)) continue
                val rx0 = max(0, tx - halo)
                val ry0 = max(0, ty - halo)
                val rx1 = min(w, x1 + halo)
                val ry1 = min(h, y1 + halo)
                val rw = rx1 - rx0
                val rh = ry1 - ry0
                source.readRect(rx0, ry0, rw, rh, px)
                for (j in 0 until rh) {
                    val from = (ry0 + j) * w + rx0
                    for (i in 0 until rw) {
                        val k = j * rw + i
                        val c = px[k]
                        pr[k] = ((c shr 16) and 0xFF) / 255f
                        pg[k] = ((c shr 8) and 0xFF) / 255f
                        pb[k] = (c and 0xFF) / 255f
                        pp[k] = (coarse[from + i].toInt() and 0xFF) / 255f
                    }
                }
                gf.filter(rw, rh, pr, pg, pb, pp, q)
                for (y in ty until y1) {
                    for (x in tx until x1) {
                        if (bands.at(x, y) != Trimap.UNKNOWN) continue
                        val v = EdgeCurve.apply(q[(y - ry0) * rw + (x - rx0)].coerceIn(0f, 1f))
                        out[y * w + x] = (v * 255f).roundToInt().toByte()
                    }
                }
            }
        }
        return out
    }
}
