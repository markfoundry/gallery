package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rotate of HEIC, PNG, WebP and the formats that cannot keep their type: what is written, and what never is. */
class RotateEngineHeifTest {
    private val dir = Files.createTempDirectory("rotate-heif").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private val heic: MediaItem = testItem(1).copy(name = "IMG_1.heic", mime = "image/heic", sizeBytes = 770_000)

    private fun phone(bytes: ByteArray, canReadLocation: Boolean = true, ext: String = "heic") = HeicPhone(bytes, canReadLocation, ext)

    /** One original on "the phone", a decoder that reads `irot` the way a phone does, and encoders of a chosen size. */
    private inner class HeicPhone(bytes: ByteArray, override val canReadLocation: Boolean, ext: String) : RotatePort {
        val original = File(dir, "original.$ext").apply { writeBytes(bytes) }
        val writes = ArrayList<HeifRotate.Patch>()
        val saved = ArrayList<Pair<String, String>>()
        val savedFiles = ArrayList<ByteArray>()
        val encoderCalls = ArrayList<Int>()
        var reencodedJpeg = 0
        var answer = WriteResult.DONE
        var damageOnWrite = false
        var changeBeforeWrite = false
        var probeIgnoresIrot = false
        var lieAboutEncoderProbe = false
        var encoderSize: ((Int) -> Long)? = null
        var saveFails = false
        private var damaged = false
        private val probes = HashMap<String, DecodeProbe>()

        override fun open(item: MediaItem): OpenSource = FileSource(original)

        override fun copyToTemp(item: MediaItem): File = File(dir, "temp-${System.nanoTime()}.${original.extension}").also { original.copyTo(it) }

        override fun platformOrientation(file: File): Int? = null

        override suspend fun writeInPlace(item: MediaItem, offset: Long, expected: ByteArray, bytes: ByteArray): WriteResult = WriteResult.FAILED

        override suspend fun writePatches(item: MediaItem, patches: List<HeifRotate.Patch>): WriteResult {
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
                    writes += p
                }
                if (damageOnWrite && !damaged) {
                    damaged = true
                    raf.seek(raf.length() - 10)
                    raf.write(0x42)
                }
            }
            return WriteResult.DONE
        }

        override fun addOrientation(file: File, orientation: Int): Boolean = false

        override fun saveCopy(item: MediaItem, file: File): Boolean = false

        override fun saveCopyAs(item: MediaItem, file: File, mime: String, extension: String): Boolean {
            if (saveFails) return false
            saved += "${item.name.substringBeforeLast('.')}_rotated.$extension" to mime
            savedFiles += file.readBytes()
            return true
        }

        override fun reencodedCopy(item: MediaItem, degrees: Int): Boolean {
            reencodedJpeg++
            return true
        }

        private fun pattern(x: Int, y: Int) = if (x < 200 && y < 150) 240 else ((x / 4 + y / 7) % 160)

        private fun flat(): DecodeProbe = DecodeProbe.of(60, 40) { x, y -> pattern(x * 10, y * 10) }

        override fun decodeProbe(file: File): DecodeProbe? {
            probes[file.path]?.let { return it }
            val h = try {
                HeifLayout.read(ArraySource(file.readBytes()))
            } catch (_: HeifUnsupported) {
                return flat()
            }
            val ispe = h.props.first { it.type == "ispe" }
            val w = Isobmff.u32(h.meta, ispe.box.body.toInt() + 4).toInt()
            val hh = Isobmff.u32(h.meta, ispe.box.body.toInt() + 8).toInt()
            val angle = if (probeIgnoresIrot) 0 else HeifRotate.angleOf(h, h.primary)
            return DecodeProbe.of(w, hh) { x, y -> pattern(x * 600 / w, y * 400 / hh) }.turned(-90 * angle)
        }

        override fun encoder(item: MediaItem, degrees: Int, format: ReencodeFormat): RotateEncoder? {
            val size = encoderSize ?: return null
            val expected = flat().turned(degrees)
            return object : RotateEncoder {
                override fun encode(quality: Int): File? {
                    encoderCalls += quality
                    val f = File(dir, "enc-${System.nanoTime()}.${format.extension}")
                    f.writeBytes(ByteArray(size(quality).toInt()) { 1 })
                    probes[f.path] = if (lieAboutEncoderProbe) expected.turned(-90) else expected
                    return f
                }

                override fun close() = Unit
            }
        }
    }

    /** An encoder whose output grows with the quality and passes the source's size at about quality 85. */
    private fun nearSource(p: HeicPhone): (Int) -> Long = { q -> (p.original.length() * (0.4 + q * 0.007)).toLong() }

    private fun run(p: HeicPhone, item: MediaItem = heic, degrees: Int = 90) = runBlocking { RotateEngine(p).rotateOutcome(item, degrees) }

    private fun angle(bytes: ByteArray, id: Long = 1): Int = HeifRotate.angleOf(HeifLayout.read(ArraySource(bytes)), id)

    private fun fresh(builder: HeifBuilder = HeifBuilder.phone(angle = 3, exifOrientation = 6), canRead: Boolean = true): Pair<HeicPhone, ByteArray> {
        val bytes = builder.build().bytes
        return phone(bytes, canRead) to bytes
    }

    @Test
    fun aHeicWithItsOwnIrotIsTurnedInPlaceAndKeepsItsSize() {
        val (p, before) = fresh()
        val out = run(p)
        assertEquals(WriteResult.DONE, out.result)
        assertEquals("Rotated, still HEIC, same size", out.message)
        val after = p.original.readBytes()
        assertEquals(before.size, after.size)
        assertEquals(2, angle(after))
        assertTrue(p.saved.isEmpty())
        assertEquals(0, p.reencodedJpeg)
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("temp-") || it.name.startsWith("rotate-") })
    }

    @Test
    fun turningLeftAfterTurningRightBringsTheFileBackExactly() {
        val (p, before) = fresh()
        assertEquals(WriteResult.DONE, run(p, degrees = 90).result)
        assertEquals(WriteResult.DONE, run(p, degrees = -90).result)
        assertTrue(p.original.readBytes().contentEquals(before))
    }

    @Test
    fun withoutLocationAccessTheOriginalIsLeftAloneAndACopyIsSavedAsHeic() {
        val (p, before) = fresh(canRead = false)
        val out = run(p)
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy as HEIC", out.message)
        assertTrue(p.original.readBytes().contentEquals(before))
        assertEquals(listOf("IMG_1_rotated.heic" to "image/heic"), p.saved)
        assertEquals(2, angle(p.savedFiles.single()))
    }

    @Test
    fun aHeicWithoutIrotIsSavedAsAHeicCopyWithTheIrotAdded() {
        val b = HeifBuilder().apply {
            val ispe = ispe(600, 400)
            item(1, "hvc1", ByteArray(400) { (it * 3).toByte() }, listOf(hvcC(), ispe))
        }
        val (p, before) = fresh(b)
        val out = run(p, degrees = -90)
        assertEquals(WriteResult.COPIED, out.result)
        assertTrue(p.original.readBytes().contentEquals(before))
        assertEquals(1, angle(p.savedFiles.single()))
        assertTrue(p.savedFiles.single().size > before.size)
        assertEquals(0, p.encoderCalls.size)
    }

    @Test
    fun aWriteThatDoesNotReadBackIsUndoneToTheLastByte() {
        val (p, before) = fresh()
        p.damageOnWrite = true
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        // The turn is taken back; only the simulated damage (outside the patched bytes) remains.
        val after = p.original.readBytes()
        assertEquals(angle(before), angle(after))
        assertEquals(1, after.indices.count { after[it] != before[it] })
        assertEquals(RotateText.failed(), out.message)
    }

    @Test
    fun aFileChangedSinceTheCheckIsNotWritten() {
        val (p, before) = fresh()
        p.changeBeforeWrite = true
        assertEquals(WriteResult.FAILED, run(p).result)
        assertTrue(p.writes.isEmpty())
        assertEquals(1, p.original.readBytes().indices.count { p.original.readBytes()[it] != before[it] })
    }

    @Test
    fun denyingTheSystemDialogChangesNothing() {
        val (p, before) = fresh()
        p.answer = WriteResult.CANCELLED
        val out = run(p)
        assertEquals(WriteResult.CANCELLED, out.result)
        assertTrue(p.original.readBytes().contentEquals(before))
    }

    @Test
    fun aDecoderThatDoesNotShowTheTurnStopsTheWriteBeforeTheOriginalIsTouched() {
        val (p, before) = fresh()
        p.probeIgnoresIrot = true
        assertEquals(WriteResult.FAILED, run(p).result)
        assertTrue(p.writes.isEmpty())
        assertTrue(p.original.readBytes().contentEquals(before))
    }

    @Test
    fun aHeicTheReaderDoesNotUnderstandIsReencodedAsHeicNearItsOldSize() {
        // Valid ftyp, then rubbish where meta should be.
        val junk = Isobmff.box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(5_000) { 7 }
        val p = phone(junk)
        p.encoderSize = nearSource(p)
        val out = run(p)
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy as HEIC", out.message)
        assertEquals(listOf("IMG_1_rotated.heic" to "image/heic"), p.saved)
        assertTrue(RotateRules.withinCap(p.savedFiles.single().size.toLong(), p.original.length()))
        assertTrue(p.encoderCalls.size in 1..6)
        assertEquals(0, p.reencodedJpeg)
    }

    @Test
    fun aHeicWithAThumbnailAndNoExifOrientationIsReencodedBecauseItsGridThumbnailWouldNotTurn() {
        // A thumbnail, no irot yet and no Exif item; 60 x 40 so the fake decoder's probe is the fake encoder's own.
        val b = HeifBuilder().apply {
            val hvc = hvcC()
            val ispe = ispe(60, 40)
            val ispeT = ispe(15, 10)
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe))
            item(2, "hvc1", ByteArray(120) { (it * 3).toByte() }, listOf(hvc, ispeT))
            ref("thmb", 2, 1)
        }
        val (p, original) = fresh(b)
        p.encoderSize = nearSource(p)
        val out = run(p)
        assertEquals(out.message, WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy as HEIC", out.message)
        assertTrue("the original is not touched", p.original.readBytes().contentEquals(original))
        assertEquals(0, p.writes.size)
        assertEquals(0, p.reencodedJpeg)
    }

    @Test
    fun aHeicCopyThatCannotStayNearTheSizeIsNeverSavedAsJpegWithoutAsking() {
        val junk = Isobmff.box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(5_000) { 7 }
        val p = phone(junk)
        p.encoderSize = { p.original.length() * 3 }   // far over 1.3 x the source at every quality
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertNotNull(out.offer)
        assertEquals("Save as JPEG copy", out.offer!!.confirm)
        assertEquals(0, p.reencodedJpeg)
        assertTrue(p.saved.isEmpty())
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("enc-") })
    }

    @Test
    fun withoutAnyHeicEncoderTheOfferIsTheOnlyWayOn() {
        val junk = Isobmff.box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(5_000) { 7 }
        val p = phone(junk)
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertNotNull(out.offer)
        assertEquals(0, p.reencodedJpeg)
    }

    @Test
    fun aReencodeThatTheDecoderShowsTheWrongWayIsNotSaved() {
        val junk = Isobmff.box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(5_000) { 7 }
        val p = phone(junk)
        p.encoderSize = nearSource(p)
        p.lieAboutEncoderProbe = true
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertTrue(p.saved.isEmpty())
        assertNotNull(out.offer)
    }

    @Test
    fun aHeicImageSequenceIsNotTouchedAndNothingIsOffered() {
        val seq = HeifBuilder.phone().apply { extraTopBoxes += Isobmff.box("moov", ByteArray(8)) }.build().bytes
        val p = phone(seq)
        p.encoderSize = nearSource(p)
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertNull(out.offer)
        assertTrue(out.message.contains("sequence"))
        assertEquals(0, p.encoderCalls.size)
        assertTrue(p.original.readBytes().contentEquals(seq))
    }

    @Test
    fun theJpegCopyIsMadeOnlyWhenAskedFor() {
        val p = phone(ByteArray(100), ext = "heic")
        val out = runBlocking { RotateEngine(p).rotateAsJpegCopy(heic, 90) }
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy", out.message)
        assertEquals(1, p.reencodedJpeg)
    }

    @Test
    fun aPngComesBackAsAPngWithinTheSizeCap() {
        val p = phone(MetadataFixtures.png(), ext = "png")
        p.encoderSize = { (p.original.length() * 1.1).toLong() }
        val png = testItem(2).copy(name = "Screenshot_1.png", mime = "image/png", sizeBytes = 1_000)
        val out = run(p, png)
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals(listOf("Screenshot_1_rotated.png" to "image/png"), p.saved)
        assertEquals("Saved a rotated copy as PNG", out.message)
        assertEquals(1, p.encoderCalls.size)
    }

    @Test
    fun aPngThatWouldBecomeMuchBiggerOffersAJpegAndSaysTransparencyGoes() {
        val p = phone(MetadataFixtures.png(), ext = "png")
        p.encoderSize = { p.original.length() * 5 }
        val png = testItem(2).copy(name = "a.png", mime = "image/png", sizeBytes = 1_000)
        val out = run(p, png)
        assertEquals(WriteResult.FAILED, out.result)
        assertTrue(out.offer!!.body.contains("transparent"))
        assertTrue(p.saved.isEmpty())
    }

    @Test
    fun aLossyWebpGoesThroughTheQualitySearchAndAMatchingLosslessOneEncodesOnce() {
        val p = phone(MetadataFixtures.webp(), ext = "webp")
        p.encoderSize = nearSource(p)
        val webp = testItem(3).copy(name = "w.webp", mime = "image/webp", sizeBytes = 1_100)
        val out = run(p, webp)
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals(listOf("w_rotated.webp" to "image/webp"), p.saved)
        assertTrue(RotateRules.withinCap(p.savedFiles.single().size.toLong(), p.original.length()))
        assertTrue(p.encoderCalls.size in 1..6)
    }

    @Test
    fun anAnimatedPngAndAGifAreNotRotatedAndNothingIsWritten() {
        val png = MetadataFixtures.png()
        val acTL = MetadataFixtures.Out().u32(8).ascii("acTL").u32(2).u32(0).u32(0).toByteArray()
        var p = phone(png.copyOfRange(0, 33) + acTL + png.copyOfRange(33, png.size), ext = "png")
        p.encoderSize = nearSource(p)
        val a = run(p, testItem(2).copy(name = "a.png", mime = "image/png", sizeBytes = 900))
        assertEquals(WriteResult.FAILED, a.result)
        assertTrue(a.message.lowercase().contains("animated"))
        assertNull(a.offer)
        assertEquals(0, p.encoderCalls.size)

        p = phone("GIF89a".toByteArray() + ByteArray(40), ext = "gif")
        p.encoderSize = nearSource(p)
        val g = run(p, testItem(4).copy(name = "g.gif", mime = "image/gif"))
        assertEquals(WriteResult.FAILED, g.result)
        assertTrue(g.message.contains("GIF"))
        assertEquals(0, p.encoderCalls.size)
    }

    @Test
    fun anAvifOffersAJpegCopyAndSaysWhy() {
        val avif = Isobmff.box("ftyp", "avif".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(100)
        val p = phone(avif, ext = "avif")
        p.encoderSize = nearSource(p)
        val out = run(p, testItem(5).copy(name = "x.avif", mime = "image/avif"))
        assertEquals(WriteResult.FAILED, out.result)
        assertTrue(out.offer!!.body.contains("AVIF"))
        assertEquals(0, p.encoderCalls.size)
        assertEquals(0, p.reencodedJpeg)
    }

    @Test
    fun theHeaderNotTheListedTypeDecidesTheStrategy() {
        // A HEIC that the library lists as image/jpeg.
        val (p, _) = fresh()
        val out = run(p, heic.copy(mime = "image/jpeg", name = "IMG_1.jpg"))
        assertEquals(WriteResult.DONE, out.result)
        assertEquals("Rotated, still HEIC, same size", out.message)
    }

    @Test
    fun aFileThatCannotBeOpenedFailsWithTheOldLine() {
        val p = object : RotatePort by HeicPhone(ByteArray(0), true, "heic") {
            override fun open(item: MediaItem): OpenSource? = null
        }
        val out = runBlocking { RotateEngine(p).rotateOutcome(heic, 90) }
        assertEquals(WriteResult.FAILED, out.result)
        assertEquals(RotateText.failed(), out.message)
    }
}
