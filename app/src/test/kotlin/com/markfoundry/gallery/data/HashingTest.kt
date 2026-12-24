package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.BlurScore
import com.markfoundry.gallery.edit.IntRaster
import com.markfoundry.gallery.edit.Pixels
import com.markfoundry.gallery.edit.Resample
import com.markfoundry.gallery.edit.TestImages
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HashingTest {
    private fun phash(r: IntRaster) = Hashing.pHash(Hashing.gray(r))
    private fun dhash(r: IntRaster) = Hashing.dHash(Hashing.gray(r))

    private val photo = TestImages.scene(400, 300, seed = 11)

    @Test
    fun sha256MatchesTheStandardVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashing.hex(Hashing.sha256(ByteArrayInputStream("abc".toByteArray()))),
        )
    }

    @Test
    fun streamingSha256EqualsOneShotOnLargeInput() {
        val data = Random(1).nextBytes(1_000_003)
        val expected = MessageDigest.getInstance("SHA-256").digest(data)
        // A stream that hands out odd-sized reads.
        val stream = object : java.io.InputStream() {
            var pos = 0
            override fun read(): Int = if (pos < data.size) data[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= data.size) return -1
                val n = minOf(len, 777, data.size - pos)
                System.arraycopy(data, pos, b, off, n)
                pos += n
                return n
            }
        }
        assertEquals(Hashing.hex(expected), Hashing.hex(Hashing.sha256(stream)))
    }

    @Test
    fun identicalPicturesHashIdentically() {
        val copy = IntRaster(photo.width, photo.height, photo.pixels.copyOf())
        assertEquals(phash(photo), phash(copy))
        assertEquals(dhash(photo), dhash(copy))
    }

    @Test
    fun aResizedCopyIsStillSimilar() {
        val small = Resample.downscale(photo, 160, 120)
        assertTrue("phash ${Hashing.hamming(phash(photo), phash(small))}", Hashing.hamming(phash(photo), phash(small)) <= 4)
        assertTrue("dhash ${Hashing.hamming(dhash(photo), dhash(small))}", Hashing.hamming(dhash(photo), dhash(small)) <= 6)
    }

    @Test
    fun aRecompressedCopyIsStillSimilar() {
        val lowQ = TestImages.recompress(photo, 0.25f)
        assertTrue(Hashing.hamming(phash(photo), phash(lowQ)) <= 6)
        assertTrue(Hashing.hamming(dhash(photo), dhash(lowQ)) <= 8)
    }

    @Test
    fun aRotatedCopyIsNotMatched() {
        // Neither hash is rotation-invariant: a turned copy is treated as a different picture.
        val turned = TestImages.rotate90(photo)
        assertTrue(Hashing.hamming(phash(photo), phash(turned)) > 12)
    }

    @Test
    fun unrelatedPicturesAreFarApart() {
        val other = TestImages.scene(400, 300, seed = 99)
        val checker = TestImages.checker(400, 300, cell = 20)
        assertTrue(Hashing.hamming(phash(photo), phash(other)) > 12)
        assertTrue(Hashing.hamming(phash(photo), phash(checker)) > 12)
        assertNotEquals(dhash(photo), dhash(checker))
    }

    @Test
    fun grayThumbnailIsAlways32By32() {
        assertEquals(32 * 32, Hashing.gray(IntRaster(5, 3)).size)
        assertEquals(32 * 32, Hashing.gray(photo).size)
        assertEquals(Pixels.luma(Pixels.rgb(10, 200, 30)), Hashing.gray(TestImages.solid(64, 64, Pixels.rgb(10, 200, 30)))[100], 0.01f)
    }

    @Test
    fun hammingCountsDifferingBits() {
        assertEquals(0, Hashing.hamming(-1L, -1L))
        assertEquals(64, Hashing.hamming(0L, -1L))
        assertEquals(2, Hashing.hamming(0b1010L, 0b0000L))
    }

    @Test
    fun perceptualBundlesHashesAndBlur() {
        val p = Hashing.perceptual(photo)
        assertEquals(phash(photo), p.pHash)
        assertEquals(dhash(photo), p.dHash)
        assertTrue(p.blur > 0f)
        assertTrue(p.detail > BlurScore.MIN_DETAIL)
    }
}
