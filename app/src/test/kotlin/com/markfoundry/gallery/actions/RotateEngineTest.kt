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
    private inner class FakePhone(bytes: ByteArray, override val canReadLocation: Boolean = true, ext: String = "jpg") : RotatePort {
        val original = File(dir, "original.$ext").apply { writeBytes(bytes) }
        val writes = ArrayList<Pair<Long, ByteArray>>()
        val copies = ArrayList<ByteArray>()
        var reencoded = 0
        var answer = WriteResult.DONE
        var damageOnWrite = false
        var changeBeforeWrite = false
        val added = HashMap<String, Int>()

        /** (name, mime) of every copy saved through [saveCopyAs]. */
        val saved = ArrayList<Pair<String, String>>()
        val savedFiles = ArrayList<ByteArray>()
        var encoderCalls = ArrayList<Int>()
        var lieAboutProbe = false
        var probeIgnoresIrot = false

        /** What the fake encoder makes at quality q: its size in bytes (null: cannot encode). */
        var encoderSize: ((Int) -> Long)? = null
        var noEncoder = false
        val probes = HashMap<String, DecodeProbe>()

        override fun open(item: MediaItem): OpenSource = FileSource(original)

        override fun copyToTemp(item: MediaItem): File = File(dir, "temp-${System.nanoTime()}.${original.extension}").also { original.copyTo(it) }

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

        override suspend fun writePatches(item: MediaItem, patches: List<HeifRotate.Patch>, snapshotSize: Long): WriteResult {
            if (answer != WriteResult.DONE) return answer
            if (changeBeforeWrite) RandomAccessFile(original, "rw").use { it.seek(patches.first().offset); it.write(byteArrayOf(9)) }
            RandomAccessFile(original, "rw").use { raf ->
                for (p in patches) {
                    val now = ByteArray(p.old.size)
                    raf.seek(p.offset)
                    raf.readFully(now)
                    if (!now.contentEquals(p.old)) return WriteResult.FAILED
                }
                for (p in patches) {
                    raf.seek(p.offset)
                    raf.write(p.bytes)
                    writes += p.offset to p.bytes
                }
                if (damageOnWrite && !damaged) {
                    damaged = true
                    raf.seek(raf.length() - 10)
                    raf.write(0x42)
                }
            }
            return WriteResult.DONE
        }

        private var damaged = false

        override fun addOrientation(file: File, orientation: Int): Boolean {
            added[file.path] = orientation
            return true
        }

        override fun saveCopy(item: MediaItem, file: File): Boolean {
            copies += file.readBytes()
            return true
        }

        override fun saveCopyAs(item: MediaItem, file: File, mime: String, extension: String): Boolean {
            saved += "${item.name.substringBeforeLast('.')}_rotated.$extension" to mime
            savedFiles += file.readBytes()
            return true
        }

        /** A decoder that reads a HEIC the way a phone does: the picture of the first item, turned by its irot. */
        override fun decodeProbe(file: File): DecodeProbe? {
            probes[file.path]?.let { return it }
            val bytes = file.readBytes()
            val h = try {
                HeifLayout.read(ArraySource(bytes))
            } catch (_: HeifUnsupported) {
                return basePng()
            }
            val ispe = h.props.first { it.type == "ispe" }
            val w = Isobmff.u32(h.meta, ispe.box.body.toInt() + 4).toInt()
            val hh = Isobmff.u32(h.meta, ispe.box.body.toInt() + 8).toInt()
            val angle = if (probeIgnoresIrot) 0 else HeifRotate.angleOf(h, h.primary)
            val stored = DecodeProbe.of(w, hh) { x, y -> pattern(x * 600 / w, y * 400 / hh) }
            return stored.turned(-90 * angle)
        }

        private fun pattern(x: Int, y: Int) = if (x < 200 && y < 150) 240 else ((x / 4 + y / 7) % 160)

        private fun basePng(): DecodeProbe = DecodeProbe.of(60, 40) { x, y -> pattern(x * 10, y * 10) }

        override fun encoder(item: MediaItem, degrees: Int, format: ReencodeFormat): RotateEncoder? {
            val size = encoderSize
            if (noEncoder || size == null) return null
            val base = basePng().turned(degrees)
            return object : RotateEncoder {
                override fun encode(quality: Int): File? {
                    encoderCalls += quality
                    val f = File(dir, "enc-${System.nanoTime()}.${format.extension}")
                    f.writeBytes(ByteArray(size(quality).toInt()) { 1 })
                    probes[f.path] = if (lieAboutProbe) base.turned(-90) else base
                    return f
                }

                override fun close() = Unit
            }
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
        val out = runBlocking { RotateEngine(phone).rotateOutcome(jpeg, 90) }
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy. Location could not be copied: the app is not allowed to read it.", out.message)
        assertTrue(phone.original.readBytes().contentEquals(before))
        assertEquals(6, JpegOrientation.find(ArraySource(phone.copies.single()))?.value)
    }

    @Test
    fun aPngIsNeverSilentlyTurnedIntoAJpeg() {
        val phone = FakePhone(MetadataFixtures.png(), ext = "png").apply { encoderSize = { 1_000L } }
        val png = testItem(2).copy(name = "IMG_2.png", mime = "image/png", sizeBytes = 900)
        val out = runBlocking { RotateEngine(phone).rotateOutcome(png, 90) }
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals(0, phone.reencoded)
        assertEquals(listOf("IMG_2_rotated.png" to "image/png"), phone.saved)
        assertEquals("Saved a rotated copy as PNG", out.message)
        assertTrue(phone.writes.isEmpty())
    }
}
