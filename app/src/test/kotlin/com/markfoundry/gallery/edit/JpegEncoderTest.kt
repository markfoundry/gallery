package com.markfoundry.gallery.edit

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class JpegEncoderTest {
    private fun encode(src: IntRaster, quality: Int = 92, chunk: Int = src.height): ByteArray {
        val out = ByteArrayOutputStream()
        val enc = JpegEncoder(out, src.width, src.height, quality)
        var y = 0
        while (y < src.height) {
            val n = minOf(chunk, src.height - y)
            enc.writeRows(src.pixels, y * src.width, n)
            y += n
        }
        enc.finish()
        return out.toByteArray()
    }

    @Test
    fun theJdkDecoderReadsItBackFaithfully() {
        val src = TestImages.scene(320, 200)
        val back = TestImages.decodeJpeg(encode(src))
        assertEquals(320, back.width)
        assertEquals(200, back.height)
        val psnr = TestImages.psnr(src, back)
        assertTrue("psnr $psnr", psnr > 38)
    }

    @Test
    fun oddSizesArePaddedAndCroppedCorrectly() {
        for ((w, h) in listOf(1 to 1, 17 to 33, 1000 to 3, 3 to 250, 16 to 16, 31 to 17)) {
            val src = TestImages.gradient(w, h)
            val back = TestImages.decodeJpeg(encode(src, quality = 95))
            assertEquals("$w x $h", w, back.width)
            assertEquals("$w x $h", h, back.height)
            assertTrue("$w x $h psnr ${TestImages.psnr(src, back)}", TestImages.psnr(src, back) > 30)
        }
    }

    @Test
    fun rowChunkingDoesNotChangeTheBytes() {
        val src = TestImages.scene(77, 61)
        val once = encode(src)
        for (chunk in intArrayOf(1, 5, 16, 32)) assertArrayEquals("chunk $chunk", once, encode(src, chunk = chunk))
    }

    @Test
    fun lowerQualityIsSmallerAndStillDecodes() {
        val src = TestImages.noise(128, 128)
        val hi = encode(src, 95)
        val lo = encode(src, 30)
        assertTrue(lo.size < hi.size / 2)
        assertTrue(TestImages.psnr(src, TestImages.decodeJpeg(lo)) < TestImages.psnr(src, TestImages.decodeJpeg(hi)))
    }

    @Test
    fun hardEdgesAndExtremesSurvive() {
        // Grey edges: 4:2:0 halves colour resolution by design, so hard colour edges are not a fair test.
        val src = TestImages.grey(TestImages.checker(96, 64, cell = 3))
        val back = TestImages.decodeJpeg(encode(src, 100))
        assertTrue("psnr ${TestImages.psnr(src, back)}", TestImages.psnr(src, back) > 30)
        val black = TestImages.decodeJpeg(encode(TestImages.solid(40, 24, Pixels.rgb(0, 0, 0))))
        val white = TestImages.decodeJpeg(encode(TestImages.solid(40, 24, Pixels.rgb(255, 255, 255))))
        assertTrue(Pixels.r(black.argb(20, 12)) <= 2)
        assertTrue(Pixels.r(white.argb(20, 12)) >= 253)
    }

    @Test
    fun fileStartsWithJfifAndEndsWithEoi() {
        val b = encode(TestImages.scene(20, 20))
        assertEquals(0xFF, b[0].toInt() and 0xFF)
        assertEquals(0xD8, b[1].toInt() and 0xFF)
        assertEquals("JFIF", String(b, 6, 4, Charsets.US_ASCII))
        assertEquals(0xFF, b[b.size - 2].toInt() and 0xFF)
        assertEquals(0xD9, b[b.size - 1].toInt() and 0xFF)
    }

    @Test
    fun huffmanTablesHoldExactlyTheBaselineSymbols() {
        val expectedAc = (setOf(0x00, 0xF0) + (0..15).flatMap { run -> (1..10).map { (run shl 4) or it } }).sorted()
        for (h in listOf(JpegEncoder.AC_Y, JpegEncoder.AC_C)) {
            assertEquals(expectedAc, h.values.sorted())
            assertEquals(h.values.size, (1..16).sumOf { h.counts[it] })
        }
        for (h in listOf(JpegEncoder.DC_Y, JpegEncoder.DC_C)) assertEquals((0..11).toList(), h.values.toList())
    }

    @Test
    fun valueCategoriesFollowTheStandard() {
        assertEquals(0, JpegEncoder.category(0))
        assertEquals(1, JpegEncoder.category(-1))
        assertEquals(2, JpegEncoder.category(3))
        assertEquals(11, JpegEncoder.category(-2047))
        assertEquals(0, JpegEncoder.bitsOf(-1, 1))
        assertEquals(0b01, JpegEncoder.bitsOf(-2, 2))
    }

    @Test
    fun wrongRowCountsAreRefused() {
        val enc = JpegEncoder(ByteArrayOutputStream(), 8, 8, 90)
        enc.writeRows(IntArray(64), 0, 4)
        try {
            enc.finish()
            fail("finish with missing rows must throw")
        } catch (_: IllegalStateException) {
        }
        try {
            enc.writeRows(IntArray(64), 0, 8)
            fail("too many rows must throw")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun encodesTwelveMegapixelsQuickly() {
        val w = 4000
        val h = 3000
        val row = IntArray(w * 16) { Pixels.rgb(it % 256, (it / 7) % 256, 128) }
        val t = System.nanoTime()
        val enc = JpegEncoder(NullOut, w, h, 92)
        var y = 0
        while (y < h) {
            val n = minOf(16, h - y)
            enc.writeRows(row, 0, n)
            y += n
        }
        enc.finish()
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("12 MP took $ms ms", ms < 15_000)
    }

    private object NullOut : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }
}
