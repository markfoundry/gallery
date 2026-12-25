package com.markfoundry.gallery.ml.cutout

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The PNG the cut-out is shared and saved as: 8-bit RGBA, so the transparency survives. Read back with the JDK's decoder. */
class PngWriterTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun encode(w: Int, h: Int, pixel: (Int, Int) -> Int): ByteArray {
        val out = ByteArrayOutputStream()
        PngWriter.writeRgba(out, w, h) { y, row -> for (x in 0 until w) row[x] = pixel(x, y) }
        return out.toByteArray()
    }

    @Test
    fun theFileStartsWithThePngSignatureAndEndsWithIend() {
        val bytes = encode(3, 2) { _, _ -> argb(255, 1, 2, 3) }
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A), bytes.take(8).map { it.toInt() and 0xFF })
        assertEquals("IEND", String(bytes, bytes.size - 8, 4, Charsets.US_ASCII))
        // The reader checks every chunk's CRC; the file is marked sRGB, RGBA at 8 bits.
        val png = PngReader.read(bytes)
        assertEquals(listOf("IHDR", "sRGB", "IDAT", "IEND"), png.chunks)
        assertEquals(8, png.bitDepth)
        assertEquals(6, png.colourType)
    }

    @Test
    fun aLargeImageIsSplitIntoSeveralIdatChunksAndStillReads() {
        // Noise does not compress, so 400 x 400 x 4 bytes is well over one 64 KB chunk.
        val rnd = java.util.Random(7)
        val noise = IntArray(400 * 400) { rnd.nextInt() }
        val png = PngReader.read(encode(400, 400) { x, y -> noise[y * 400 + x] })
        assertTrue(png.chunks.count { it == "IDAT" } > 1)
        assertEquals(noise[123 * 400 + 321], png.argb(321, 123))
    }

    @Test
    fun transparencyAndColourSurviveARoundTrip() {
        val pixels = mapOf(
            (0 to 0) to argb(0, 0, 0, 0),
            (1 to 0) to argb(77, 200, 100, 50),
            (2 to 0) to argb(255, 12, 34, 56),
            (0 to 1) to argb(1, 255, 255, 255),
            (1 to 1) to argb(254, 0, 0, 1),
            (2 to 1) to argb(128, 5, 6, 7),
        )
        val bytes = encode(3, 2) { x, y -> pixels.getValue(x to y) }
        val image = PngReader.read(bytes)
        assertEquals(3, image.width)
        assertEquals(2, image.height)
        assertTrue("the PNG keeps an alpha channel", image.hasAlpha)
        // Straight alpha: every pixel comes back as written. A fully transparent one is written as (0, 0, 0, 0): the
        // writer never stores a colour under alpha 0, whatever the row held (see noColourIsStoredUnderAlphaZero).
        for ((xy, want) in pixels) assertEquals("pixel at $xy", want, image.argb(xy.first, xy.second))
    }

    @Test
    fun aLargerPictureRoundTripsExactlyThroughTheUpFilter() {
        val w = 300
        val h = 211
        val raw = { x: Int, y: Int -> argb((x * 5 + y) % 256, (x * 3) % 256, (y * 7) % 256, (x * y) % 256) }
        val px = { x: Int, y: Int -> raw(x, y).let { if (it ushr 24 == 0) 0 else it } }
        val image = PngReader.read(encode(w, h, raw))
        assertEquals(w, image.width)
        assertEquals(h, image.height)
        var bad = 0
        for (y in 0 until h) for (x in 0 until w) if (image.argb(x, y) != px(x, y)) bad++
        assertEquals(0, bad)
    }

    @Test
    fun noColourIsStoredUnderAlphaZero() {
        // A row that carries the photo's colour under a transparent pixel (the old behaviour of the cut-out) comes out black.
        val image = PngReader.read(encode(2, 1) { x, _ -> if (x == 0) argb(0, 200, 100, 50) else argb(1, 200, 100, 50) })
        assertEquals(0, image.argb(0, 0))
        assertEquals(argb(1, 200, 100, 50), image.argb(1, 0))
    }

    /** The JDK's own decoder, called by name: the unit tests compile against the Android jar, which has no javax.imageio, but the JVM that runs them does. */
    @Test
    fun theJdksOwnDecoderReadsTheFileAndSeesTheSamePixels() {
        val imageIo = try { Class.forName("javax.imageio.ImageIO") } catch (_: ClassNotFoundException) { null }
        org.junit.Assume.assumeTrue("this JVM has no javax.imageio", imageIo != null)
        val w = 37
        val h = 23
        val px = { x: Int, y: Int -> if ((x + y) % 5 == 0) 0 else argb(1 + (x * 6 + y) % 255, (x * 7) % 256, (y * 11) % 256, (x + y) % 256) }
        val image = imageIo!!.getMethod("read", java.io.InputStream::class.java).invoke(null, java.io.ByteArrayInputStream(encode(w, h, px)))
        assertTrue("ImageIO could not read the file", image != null)
        val type = image!!.javaClass
        assertEquals(w, type.getMethod("getWidth").invoke(image))
        assertEquals(h, type.getMethod("getHeight").invoke(image))
        val rgb = type.getMethod("getRGB", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        var bad = 0
        for (y in 0 until h) for (x in 0 until w) if (rgb.invoke(image, x, y) != px(x, y)) bad++
        assertEquals(0, bad)
    }

    @Test
    fun aTransparentPictureIsSmall() {
        val bytes = encode(1000, 1000) { _, _ -> 0 }
        assertTrue("${bytes.size} bytes", bytes.size < 20_000)
    }

    @Test
    fun oneByOneAndOneRowWork() {
        assertEquals(argb(255, 9, 9, 9), PngReader.read(encode(1, 1) { _, _ -> argb(255, 9, 9, 9) }).argb(0, 0))
        val strip = PngReader.read(encode(50, 1) { x, _ -> argb(255, x, 0, 0) })
        assertEquals(50, strip.width)
        assertEquals(1, strip.height)
        assertEquals(argb(255, 49, 0, 0), strip.argb(49, 0))
    }

    @Test
    fun rowsAreAskedForInOrderOnce() {
        val asked = ArrayList<Int>()
        PngWriter.writeRgba(ByteArrayOutputStream(), 4, 5) { y, _ -> asked += y }
        assertEquals(listOf(0, 1, 2, 3, 4), asked)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anEmptyPictureIsRefused() {
        PngWriter.writeRgba(ByteArrayOutputStream(), 0, 5) { _, _ -> }
    }
}
