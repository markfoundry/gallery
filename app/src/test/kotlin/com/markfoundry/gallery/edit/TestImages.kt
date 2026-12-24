package com.markfoundry.gallery.edit

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic pictures for the engine tests (no files, no downloads). */
object TestImages {
    /** A smooth "photo": gradients, a soft disc and a few soft bars, all colours in 20..235. */
    fun scene(w: Int, h: Int, seed: Int = 1): IntRaster {
        val rnd = Random(seed)
        val cx = w * (0.3 + 0.4 * rnd.nextDouble())
        val cy = h * (0.3 + 0.4 * rnd.nextDouble())
        val rad = minOf(w, h) * (0.2 + 0.1 * rnd.nextDouble())
        val phase = rnd.nextDouble() * 6
        return IntRaster(w, h, IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val gx = x.toDouble() / w
            val gy = y.toDouble() / h
            val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
            val disc = 1 / (1 + exp((d - rad) / (minOf(w, h) * 0.02)))
            val bars = 0.5 + 0.5 * sin(gx * 9 + phase) * cos(gy * 5)
            val r = 40 + 150 * gx + 40 * disc
            val g = 50 + 120 * gy * (0.6 + 0.4 * bars) + 30 * disc
            val b = 200 - 140 * gx * gy + 20 * bars
            Pixels.rgb(r.toInt().coerceIn(20, 235), g.toInt().coerceIn(20, 235), b.toInt().coerceIn(20, 235))
        })
    }

    /** Hard-edged detail: a checkerboard of [cell] px with a coloured stripe pattern. */
    fun checker(w: Int, h: Int, cell: Int = 4): IntRaster = IntRaster(w, h, IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val on = ((x / cell) + (y / cell)) % 2 == 0
        if (on) Pixels.rgb(230, 220, 40 + (x * 7) % 200) else Pixels.rgb(20, 30 + (y * 5) % 200, 60)
    })

    fun noise(w: Int, h: Int, seed: Int = 7): IntRaster {
        val rnd = Random(seed)
        return IntRaster(w, h, IntArray(w * h) { Pixels.rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)) })
    }

    /** Smooth colour ramps, about 0.2 levels per pixel whatever the size (thin images stay smooth). */
    fun gradient(w: Int, h: Int): IntRaster = IntRaster(w, h, IntArray(w * h) { i ->
        val x = (i % w % 1000) / 1000.0
        val y = (i / w % 1000) / 1000.0
        Pixels.rgb((40 + 170 * x).toInt(), (60 + 140 * y).toInt(), (200 - 100 * (x + y) / 2).toInt())
    })

    fun grey(src: IntRaster): IntRaster = IntRaster(src.width, src.height, IntArray(src.pixels.size) {
        val l = Pixels.luma(src.pixels[it]).toInt().coerceIn(0, 255)
        Pixels.rgb(l, l, l)
    })

    fun solid(w: Int, h: Int, argb: Int): IntRaster = IntRaster(w, h, IntArray(w * h) { argb })

    /** Box blur of radius [r], applied [passes] times (three passes look Gaussian). */
    fun blur(src: IntRaster, r: Int, passes: Int = 3): IntRaster {
        var cur = src
        repeat(passes) {
            val out = IntArray(cur.pixels.size)
            for (y in 0 until cur.height) for (x in 0 until cur.width) {
                var sr = 0; var sg = 0; var sb = 0; var n = 0
                for (dy in -r..r) for (dx in -r..r) {
                    val p = cur.argb((x + dx).coerceIn(0, cur.width - 1), (y + dy).coerceIn(0, cur.height - 1))
                    sr += Pixels.r(p); sg += Pixels.g(p); sb += Pixels.b(p); n++
                }
                out[y * cur.width + x] = Pixels.rgb(sr / n, sg / n, sb / n)
            }
            cur = IntRaster(cur.width, cur.height, out)
        }
        return cur
    }

    fun rotate90(src: IntRaster): IntRaster {
        val w = src.height
        val h = src.width
        return IntRaster(w, h, IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            src.argb(y, src.height - 1 - x)
        })
    }

    // The JDK's ImageIO through reflection: unit tests compile against android.jar, which has no
    // java.awt or javax.imageio, but they run on a desktop JDK that does.
    private val bufferedImage by lazy { Class.forName("java.awt.image.BufferedImage") }
    private val imageIo by lazy { Class.forName("javax.imageio.ImageIO") }

    private fun toBuffered(src: Raster): Any {
        val img = bufferedImage.getConstructor(Int::class.java, Int::class.java, Int::class.java).newInstance(src.width, src.height, 1) // TYPE_INT_RGB
        val rgb = IntArray(src.width * src.height) { src.argb(it % src.width, it / src.width) and 0xFFFFFF }
        bufferedImage.getMethod("setRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
            .invoke(img, 0, 0, src.width, src.height, rgb, 0, src.width)
        return img
    }

    private fun fromBuffered(img: Any): IntRaster {
        val w = bufferedImage.getMethod("getWidth").invoke(img) as Int
        val h = bufferedImage.getMethod("getHeight").invoke(img) as Int
        val px = IntArray(w * h)
        bufferedImage.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
            .invoke(img, 0, 0, w, h, px, 0, w)
        for (i in px.indices) px[i] = px[i] or (0xFF shl 24)
        return IntRaster(w, h, px)
    }

    /** Encodes with the JDK's own JPEG writer at [quality] 0..1 and decodes it again. */
    fun recompress(src: IntRaster, quality: Float): IntRaster {
        val bytes = ByteArrayOutputStream()
        val writer = (imageIo.getMethod("getImageWritersByFormatName", String::class.java).invoke(null, "jpeg") as Iterator<*>).next()!!
        val writerClass = Class.forName("javax.imageio.ImageWriter")
        val out = imageIo.getMethod("createImageOutputStream", Any::class.java).invoke(null, bytes)
        writerClass.getMethod("setOutput", Any::class.java).invoke(writer, out)
        val param = writerClass.getMethod("getDefaultWriteParam").invoke(writer)
        val paramClass = Class.forName("javax.imageio.ImageWriteParam")
        paramClass.getMethod("setCompressionMode", Int::class.java).invoke(param, 2) // MODE_EXPLICIT
        paramClass.getMethod("setCompressionQuality", Float::class.java).invoke(param, quality)
        val iioImageClass = Class.forName("javax.imageio.IIOImage")
        val renderedImage = Class.forName("java.awt.image.RenderedImage")
        val iio = iioImageClass.getConstructor(renderedImage, java.util.List::class.java, Class.forName("javax.imageio.metadata.IIOMetadata"))
            .newInstance(toBuffered(src), null, null)
        writerClass.getMethod("write", Class.forName("javax.imageio.metadata.IIOMetadata"), iioImageClass, paramClass).invoke(writer, null, iio, param)
        (out as java.io.Closeable).close()
        writerClass.getMethod("dispose").invoke(writer)
        return decodeJpeg(bytes.toByteArray())
    }

    fun decodeJpeg(bytes: ByteArray): IntRaster =
        fromBuffered(imageIo.getMethod("read", java.io.InputStream::class.java).invoke(null, ByteArrayInputStream(bytes))!!)

    fun psnr(a: Raster, b: Raster): Double {
        require(a.width == b.width && a.height == b.height)
        var se = 0.0
        for (y in 0 until a.height) for (x in 0 until a.width) {
            val p = a.argb(x, y)
            val q = b.argb(x, y)
            for (s in intArrayOf(16, 8, 0)) {
                val d = ((p shr s) and 0xFF) - ((q shr s) and 0xFF)
                se += d * d
            }
        }
        val mse = se / (a.width * a.height * 3)
        return if (mse == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mse)
    }

    /** Mean absolute channel difference. */
    fun meanDiff(a: Raster, b: Raster): Double {
        require(a.width == b.width && a.height == b.height) { "size ${a.width}x${a.height} vs ${b.width}x${b.height}" }
        var s = 0.0
        for (y in 0 until a.height) for (x in 0 until a.width) {
            val p = a.argb(x, y)
            val q = b.argb(x, y)
            s += abs(Pixels.r(p) - Pixels.r(q)) + abs(Pixels.g(p) - Pixels.g(q)) + abs(Pixels.b(p) - Pixels.b(q))
        }
        return s / (a.width * a.height * 3)
    }

    fun meanLuma(a: Raster, x0: Int = 0, y0: Int = 0, x1: Int = a.width, y1: Int = a.height): Double {
        var s = 0.0
        for (y in y0 until y1) for (x in x0 until x1) s += Pixels.luma(a.argb(x, y))
        return s / ((x1 - x0) * (y1 - y0))
    }
}
