package com.markfoundry.gallery.data

import com.markfoundry.gallery.edit.FeatureDetector
import java.io.FileNotFoundException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A corrupt, cut or huge file must give a placeholder, never a crash: every decoder path goes through [decodeOrNull]. */
class SafeDecodeTest {
    @Test
    fun anyFailureOfADecodeIsNoImage() {
        val seen = mutableListOf<Throwable>()
        for (t in listOf(FileNotFoundException("gone"), SecurityException("revoked"), IllegalStateException("bad header"), OutOfMemoryError("50 MP"), StackOverflowError(), NoSuchMethodError("old platform"))) {
            assertNull(decodeOrNull(onFailure = { seen += it }) { throw t })
        }
        assertEquals(6, seen.size)
        assertTrue(seen.last() is NoSuchMethodError)
    }

    @Test
    fun aDecodeThatWorksIsReturned() {
        assertEquals("bitmap", decodeOrNull { "bitmap" })
    }

    @Test
    fun cancellingIsNotAFailure() {
        val c = CancellationException("left the screen")
        try {
            decodeOrNull { throw c }
            fail("cancellation must reach the coroutine")
        } catch (e: CancellationException) {
            assertSame(c, e)
        }
    }

    @Test
    fun theFeatureDetectorReadsAnyCutOrRandomHeader() {
        // The editor and the viewer read Ultra HDR and Motion Photo markers from raw bytes (edit/MediaFeatures.kt).
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0x7F, 0x7F) + "http://ns.adobe.com/xap/1.0/\u0000".toByteArray()
        for (n in 0..jpeg.size) FeatureDetector.detect(jpeg.copyOf(n))
        FeatureDetector.detect(ByteArray(10_000) { (it * 131).toByte() }, ByteArray(3) { 0xFF.toByte() })
        // A segment length of 0 or 1 stops the walk instead of looping.
        FeatureDetector.detect(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, 1, 0, 0))
    }

    @Test
    fun theMotionPhotoReaderReadsAnyCutOrRandomFile() {
        val random = ByteArray(20_000) { (it * 7919).toByte() }
        for (n in listOf(0, 1, 2, 3, 100, 4096, random.size)) {
            val file = random.copyOf(n)
            MotionPhotoReader.locate(file.copyOf(minOf(file.size, MotionPhotoReader.HEAD_BYTES)), file.size.toLong()) { pos, count ->
                if (pos < 0 || pos >= file.size) null else file.copyOfRange(pos.toInt(), minOf(file.size, (pos + count).toInt()))
            }
        }
        // The reader that fails half way (the file shrank) is a missing clip, not a crash.
        MotionPhotoReader.locate(random.copyOf(4096), 1_000_000L) { _, _ -> null }
    }
}
