package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P1 #7: the in-place rotate is verified on a temp copy and can never leave a half-written original. */
class RotateEngineTest {
    private val dir = Files.createTempDirectory("rotate").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    /** One original file on "the phone"; ExifInterface's reading stands in as the pure parser. */
    private inner class FakePhone(bytes: ByteArray, override val canReadLocation: Boolean = true) : RotatePort {
        val original = File(dir, "original.jpg").apply { writeBytes(bytes) }
        val writes = ArrayList<Pair<Long, ByteArray>>()
        val copies = ArrayList<ByteArray>()
        var reencoded = 0
        var answer = WriteResult.DONE
        var damageOnWrite = false
        var changeBeforeWrite = false
        val added = HashMap<String, Int>()

        override fun open(item: MediaItem): OpenSource = FileSource(original)

        override fun copyToTemp(item: MediaItem): File = File(dir, "temp-${System.nanoTime()}.jpg").also { original.copyTo(it) }

        override fun platformOrientation(file: File): Int? = added[file.path] ?: FileSource(file).use { JpegOrientation.find(it)?.value }

        override suspend fun writeInPlace(item: MediaItem, offset: Long, expected: ByteArray, bytes: ByteArray): WriteResult {
            if (answer != WriteResult.DONE) return answer
            if (changeBeforeWrite) RandomAccessFile(original, "rw").use { it.seek(offset); it.write(byteArrayOf(9, 9)) }
            RandomAccessFile(original, "rw").use { raf ->
                val now = ByteArray(expected.size)
                raf.seek(offset)
                raf.readFully(now)
                if (!now.contentEquals(expected)) return WriteResult.FAILED
                raf.seek(offset)
                raf.write(bytes)
                if (damageOnWrite && writes.isEmpty()) {
                    raf.seek(raf.length() - 10)
                    raf.write(0x42)
                }
            }
            writes += offset to bytes
            return WriteResult.DONE
        }

        override fun addOrientation(file: File, orientation: Int): Boolean {
            added[file.path] = orientation
            return true
        }

        override fun saveCopy(item: MediaItem, file: File): Boolean {
            copies += file.readBytes()
            return true
        }

        override fun reencodedCopy(item: MediaItem, degrees: Int): Boolean {
            reencoded++
            return true
        }
    }

    private val jpeg: MediaItem = testItem(1)

    private fun rotate(phone: FakePhone, degrees: Int = 90, item: MediaItem = jpeg) = runBlocking { RotateEngine(phone).rotate(item, degrees) }

    @Test
    fun aJpegIsRotatedInPlaceByChangingOnlyItsOrientation() {
        val before = MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little = false, orientation = 1))
        val phone = FakePhone(before)
        assertEquals(WriteResult.DONE, rotate(phone))
        val after = phone.original.readBytes()
        assertEquals(6, JpegOrientation.find(ArraySource(after))?.value)
        val at = phone.writes.single().first
        assertTrue(JpegOrientation.differsOnlyAt(ArraySource(before), ArraySource(after), at, 2))
        // Rotating is not stripping: the original's location stays.
        assertTrue(LocationStrip.plan(ArraySource(after)) is StripPlan.Strip)
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("temp-") })
    }

    @Test
    fun whenTheCopyDoesNotVerifyTheOriginalIsNeverWritten() {
        val before = MetadataFixtures.jpeg()
        val phone = object : RotatePort by FakePhone(before) {
            // The copy should read 3 (6 turned right); the platform disagrees.
            override fun platformOrientation(file: File): Int = 1
        }
        assertEquals(WriteResult.FAILED, runBlocking { RotateEngine(phone).rotate(jpeg, 90) })
        assertTrue(File(dir, "original.jpg").readBytes().contentEquals(before))
    }

    @Test
    fun aWriteThatDoesNotReadBackIsUndone() {
        val before = MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little = true, orientation = 1))
        val phone = FakePhone(before).apply { damageOnWrite = true }
        assertEquals(WriteResult.FAILED, rotate(phone))
        // The orientation is put back; only the simulated damage (outside the 2 bytes) remains.
        assertEquals(1, JpegOrientation.find(ArraySource(phone.original.readBytes()))?.value)
        assertEquals(2, phone.writes.size)
    }

    @Test
    fun aFileChangedSinceTheCheckIsNotWritten() {
        val phone = FakePhone(MetadataFixtures.jpeg()).apply { changeBeforeWrite = true }
        assertEquals(WriteResult.FAILED, rotate(phone))
        assertTrue(phone.writes.isEmpty())
    }

    @Test
    fun denyingTheSystemDialogChangesNothing() {
        val before = MetadataFixtures.jpeg()
        val phone = FakePhone(before).apply { answer = WriteResult.CANCELLED }
        assertEquals(WriteResult.CANCELLED, rotate(phone))
        assertTrue(phone.original.readBytes().contentEquals(before))
    }

    @Test
    fun aJpegWithoutAnOrientationTagIsSavedAsALosslessCopy() {
        val before = MetadataFixtures.jpeg(exif = null)
        val phone = FakePhone(before)
        assertEquals(WriteResult.COPIED, rotate(phone, -90))
        assertTrue(phone.original.readBytes().contentEquals(before))
        assertEquals(1, phone.copies.size)
        assertEquals(JpegOrientation.pixelHash(ArraySource(before)), JpegOrientation.pixelHash(ArraySource(phone.copies[0])))
    }

    @Test
    fun withoutLocationPermissionTheRotateIsACopySoTheOriginalKeepsItsGps() {
        val before = MetadataFixtures.jpeg(exif = MetadataFixtures.tiff(little = false, orientation = 1))
        val phone = FakePhone(before, canReadLocation = false)
        assertEquals(WriteResult.COPIED, rotate(phone))
        assertTrue(phone.original.readBytes().contentEquals(before))
        assertEquals(6, JpegOrientation.find(ArraySource(phone.copies.single()))?.value)
    }

    @Test
    fun otherFormatsAreSavedAsReencodedCopies() {
        val phone = FakePhone(MetadataFixtures.png())
        assertEquals(WriteResult.COPIED, rotate(phone, item = testItem(2).copy(mime = "image/heic")))
        assertEquals(1, phone.reencoded)
        assertTrue(phone.writes.isEmpty())
    }
}
