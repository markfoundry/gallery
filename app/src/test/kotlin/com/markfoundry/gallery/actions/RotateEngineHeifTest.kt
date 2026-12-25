package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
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
        var patchCalls = 0
        private var ioWrites = 0

        /** The n-th write of the phone (1-based, over all calls) lands and then throws. */
        var failWriteNumber = 0

        /** The writes with these numbers throw without landing (a disk that went away). */
        var failWrites: IntRange = IntRange.EMPTY

        /** Every [writePatches] after the first one fails at once (the engine's own restore cannot write either). */
        var failRestoreCalls = false
        var throwInWritePatches = false

        /** Called once, after the first write has landed (a test cancels the caller or runs the phone out of memory here). */
        var onLanded: (() -> Unit)? = null
        var oomOnNextOpen = false

        /** The phone's decode budget in pixels. */
        var budget = 48_000_000L

        override fun decodeBudget(): Long = budget
        var throwIn: String? = null

        /** The decoder shows [KnownPixels] turned by the raw irot byte of the primary, per the standard's words, not per HeifRotate. */
        var knownPixels = false
        var changeBeforeWrite = false
        var probeIgnoresIrot = false
        var lieAboutEncoderProbe = false
        var encoderSize: ((Int) -> Long)? = null
        var saveFails = false
        private var damaged = false
        private val probes = HashMap<String, DecodeProbe>()

        override fun open(item: MediaItem): OpenSource {
            if (throwIn == "open") throw java.io.IOException("open failed")
            if (oomOnNextOpen) {
                oomOnNextOpen = false
                throw OutOfMemoryError("test")
            }
            return FileSource(original)
        }

        override fun copyToTemp(item: MediaItem): File {
            if (throwIn == "copyToTemp") throw java.io.IOException("no space left")
            return File(dir, "temp-${System.nanoTime()}.${original.extension}").also { original.copyTo(it) }
        }

        /** What the phone's Exif reader says of a patched file, when a test wants it to disagree with the bytes. */
        var platformSays: Int? = null

        /** Like ExifInterface on a HEIC: the Orientation of the Exif item, 1 (normal) when there is none or it cannot be read. */
        override fun platformOrientation(file: File): Int? {
            platformSays?.let { return it }
            val bytes = file.readBytes()
            val src = ArraySource(bytes)
            val h = try {
                HeifLayout.read(src)
            } catch (_: HeifUnsupported) {
                return null
            }
            val item = h.items.values.firstOrNull { it.type == "Exif" } ?: return 1
            val r = h.dataRanges(item.id)?.singleOrNull() ?: return 1
            val tiff = r.start + 4 + Isobmff.u32(src.read(r.start, 4), 0)
            return (JpegOrientation.readTiff(src, tiff, r.end) as? JpegOrientation.TiffOrientation.Read)?.found?.value ?: 1
        }

        override suspend fun writePatches(item: MediaItem, patches: List<HeifRotate.Patch>, snapshotSize: Long): WriteResult {
            patchCalls++
            if (answer != WriteResult.DONE) return answer
            if (failRestoreCalls && patchCalls > 1) return WriteResult.FAILED
            if (throwInWritePatches) throw IllegalStateException("the port misbehaved")
            if (changeBeforeWrite) RandomAccessFile(original, "rw").use { it.seek(patches.first().offset); it.write(byteArrayOf(9)) }
            val result = RandomAccessFile(original, "rw").use { raf ->
                // The same strict write the phone uses, over a file that can be made to fail.
                val inner = ChannelIo(raf.channel, raf.channel)
                val io = object : PatchIo by inner {
                    override fun write(offset: Long, bytes: ByteArray): Int {
                        val number = ++ioWrites
                        if (number in failWrites) throw java.io.IOException("write $number: disk gone")
                        val n = inner.write(offset, bytes)
                        writes += patches.firstOrNull { it.offset == offset } ?: HeifRotate.Patch(offset, ByteArray(0), bytes)
                        if (number == failWriteNumber) throw java.io.IOException("write $number failed after it landed")
                        return n
                    }
                }
                PatchWrite.apply(io, patches, snapshotSize)
            }
            if (result == WriteResult.DONE && onLanded != null) {
                val hook = onLanded!!
                onLanded = null
                hook()
                currentCoroutineContext().ensureActive()
            }
            if (result == WriteResult.DONE && damageOnWrite && !damaged) {
                damaged = true
                RandomAccessFile(original, "rw").use { raf ->
                    raf.seek(raf.length() - 10)
                    raf.write(0x42)
                }
            }
            return result
        }

        val journal = RotateJournal(File(dir, "journal"))

        /** The note cannot be kept (a full disk): the engine must write nothing. */
        var journalFails = false
        var journalEnds = 0

        override fun journalBegin(item: MediaItem, snapshotSize: Long, patches: List<HeifRotate.Patch>) {
            if (journalFails) throw java.io.IOException("no space left for the note")
            journal.begin(RotateJournal.Entry("item:${item.id}", snapshotSize, patches))
        }

        override fun journalEnd(item: MediaItem) {
            journalEnds++
            journal.end("item:${item.id}")
        }

        override fun journalPending(item: MediaItem): RotateJournal.Entry? = journal.pending("item:${item.id}")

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
            if (throwIn == "decodeProbe") throw java.io.IOException("decoder failed")
            probes[file.path]?.let { return it }
            val h = try {
                HeifLayout.read(ArraySource(file.readBytes()))
            } catch (_: HeifUnsupported) {
                return flat()
            }
            if (knownPixels) {
                val irot = h.propsOf(h.primary).firstOrNull { it.second.type == "irot" }
                val byte = irot?.let { h.meta[it.second.box.body.toInt()].toInt() and 3 } ?: 0
                return KnownPixels.probe(KnownPixels.SHOWN[byte])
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
        assertEquals("Saved a rotated copy as HEIC. Location could not be copied: the app is not allowed to read it.", out.message)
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
    fun aHeifCopyKeepsTheHeifNameAndType() {
        val heif = heic.copy(name = "IMG_1.heif", mime = "image/heif")
        val (p, _) = fresh(canRead = false)
        val out = runBlocking { RotateEngine(p).rotateOutcome(heif, 90) }
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals(listOf("IMG_1_rotated.heif" to "image/heif"), p.saved)
        // The re-encode of a file the reader does not understand does too.
        val q = phone(junkHeic)
        q.encoderSize = nearSource(q)
        val again = runBlocking { RotateEngine(q).rotateAsHeicCopy(heif, 90) }
        assertEquals(WriteResult.COPIED, again.result)
        assertEquals(listOf("IMG_1_rotated.heif" to "image/heif"), q.saved)
    }

    @Test
    fun theTurnTheFileShowsIsTheKnownRotatedPicture_notOnlyWhatHeifRotateCallsRight() {
        // The fake decoder shows 1 2 3 / 4 5 6 turned by the raw irot byte as the standard says; the expected result is typed by hand.
        val exifFor = intArrayOf(1, 8, 3, 6)
        for (start in 0..3) {
            for ((degrees, table) in listOf(90 to KnownPixels.RIGHT_OF, -90 to KnownPixels.LEFT_OF)) {
                val (p, _) = fresh(HeifBuilder.phone(angle = start, exifOrientation = exifFor[start]))
                p.knownPixels = true
                val out = run(p, degrees = degrees)
                assertEquals("start $start, $degrees: ${out.message}", WriteResult.DONE, out.result)
                val shown = p.decodeProbe(p.original)!!
                val expected = KnownPixels.probe(table[start])
                assertEquals("start $start, $degrees", expected.cells.toList(), shown.cells.toList())
                assertEquals(expected.width, shown.width)
            }
        }
    }

    @Test
    fun aPlatformThatReadsAnotherOrientationThanWasPatchedStopsTheWriteBeforeTheOriginalIsTouched() {
        // The bytes say Exif 3 after the turn, but the phone's own reader does not agree: nothing is written.
        val (p, before) = fresh()
        p.platformSays = 1
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertNull(out.offer)
        assertEquals(0, p.patchCalls)
        assertTrue(p.original.readBytes().contentEquals(before))
        // The same for a rebuilt copy: nothing is saved.
        val b = HeifBuilder().apply {
            val hvc = hvcC()
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvc, ispe(60, 40)))
            exifItem(3, 1)
        }
        val (q, _) = fresh(b)
        q.platformSays = 1
        assertEquals(WriteResult.FAILED, run(q).result)
        assertTrue(q.saved.isEmpty())
    }

    @Test
    fun theWriteGoesAheadWhenThePhoneReadsTheNewOrientation() {
        val (p, _) = fresh()
        assertEquals(WriteResult.DONE, run(p).result)
        assertEquals(3, p.platformOrientation(p.original))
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
    fun anIoErrorMidWriteLeavesTheFileAsItWasAndSaysTheOldLine() {
        val (p, before) = fresh()
        p.failWriteNumber = 2
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertEquals(RotateText.failed(), out.message)
        assertTrue("every byte as it was", p.original.readBytes().contentEquals(before))
    }

    @Test
    fun aTurnedThumbnailWithAStaleExifValueNeverStaysWhenTheWriteBreaksHalfWay() {
        // The irot (thumbnail and primary share it) lands, the Exif write breaks, and the phone's own undo cannot write either.
        val (p, before) = fresh()
        p.failWriteNumber = 2
        p.failWrites = 3..4
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertTrue("the engine put the turn back by itself", p.original.readBytes().contentEquals(before))
        assertEquals(RotateText.failed(), out.message)
    }

    @Test
    fun aRestoreThatCannotBeDoneIsSaidAndNotPassedOffAsAPlainFailure() {
        val (p, before) = fresh()
        p.failWriteNumber = 2
        p.failWrites = 3..1000
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertEquals(RotateText.notRestored(), out.message)
        assertTrue("the screen reloads the photo", out.fileMayHaveChanged)
        assertEquals("the turn is still in the file", angle(p.original.readBytes()) , (angle(before) + 3) % 4)
    }

    @Test
    fun aReadBackThatDoesNotMatchWhoseRestoreFailsSaysSoToo() {
        val (p, _) = fresh()
        p.damageOnWrite = true
        p.failRestoreCalls = true
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertEquals(RotateText.notRestored(), out.message)
    }

    @Test
    fun aPortThatThrowsNeverCrashesTheRotate() {
        for (where in listOf("open", "copyToTemp", "decodeProbe")) {
            val (p, before) = fresh()
            p.throwIn = where
            val out = run(p)
            assertEquals(where, WriteResult.FAILED, out.result)
            assertEquals(where, RotateText.failed(), out.message)
            assertTrue(where, p.original.readBytes().contentEquals(before))
        }
        val (p, before) = fresh()
        p.throwInWritePatches = true
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertTrue(p.original.readBytes().contentEquals(before))
    }

    @Test
    fun aCallerThatGoesAwayAfterAHeicWriteLandedFindsItPutBack() {
        val (p, before) = fresh()
        var outcome: RotateOutcome? = null
        runBlocking {
            val job = launch { outcome = RotateEngine(p).rotateOutcome(heic, 90) }
            p.onLanded = { job.cancel() }
            job.join()
            assertTrue(job.isCancelled)
        }
        assertNull(outcome)
        assertTrue("the original is as it was", p.original.readBytes().contentEquals(before))
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("temp-") || it.name.startsWith("rotate-") })
    }

    @Test
    fun anOutOfMemoryReadingTheHeicBackIsPutBackAndSaidAsAFailure() {
        val (p, before) = fresh()
        p.onLanded = { p.oomOnNextOpen = true }
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertEquals(RotateText.failed(), out.message)
        assertTrue(p.original.readBytes().contentEquals(before))
    }

    /** A phone file whose thumbnail and picture have their own irot, so the turn is three separate writes (thumbnail, picture, Exif). */
    private fun separateIrots() = HeifBuilder.phone(angle = 3, exifOrientation = 6, share = false)

    @Test
    fun aRotateTheAppWasKilledInIsPutRightAtTheNextRotateOfThatPhoto() {
        val (p, before) = fresh(separateIrots())
        // The first write lands (the thumbnail's irot), then the process dies: nothing more is written, not even the put-back.
        p.failWrites = 2..1000
        val first = run(p)
        assertEquals(RotateText.notRestored(), first.message)
        val half = p.original.readBytes()
        assertEquals("the thumbnail turned", (angle(before, 2) + 3) % 4, angle(half, 2))
        assertEquals("the picture did not", angle(before, 1), angle(half, 1))
        assertNotNull("the note is kept", p.journal.pending("item:1"))
        // The phone is back: the next rotate puts the file right first, then turns it, thumbnail and picture alike.
        p.failWrites = IntRange.EMPTY
        val out = run(p)
        assertEquals(out.message, WriteResult.DONE, out.result)
        val after = p.original.readBytes()
        assertEquals((angle(before, 1) + 3) % 4, angle(after, 1))
        assertEquals(angle(after, 1), angle(after, 2))
        assertEquals(0, p.encoderCalls.size)
        assertNull("the note is gone", p.journal.pending("item:1"))
    }

    @Test
    fun aFinishedWriteWhoseNoteWasLeftBehindIsNeverUndone() {
        val b = separateIrots().build().bytes
        val (p, _) = fresh(separateIrots())
        assertEquals(WriteResult.DONE, run(p).result)
        // The note of that finished write is still there (the delete failed): the next rotate must not turn it back first.
        val plan = HeifRotate.plan(ArraySource(b), 90) as HeifRotate.Plan.InPlace
        p.journal.begin(RotateJournal.Entry("item:1", b.size.toLong(), plan.patches))
        assertEquals(WriteResult.DONE, run(p).result)
        assertEquals("turned twice, not once", (angle(b, 1) + 6) % 4, angle(p.original.readBytes(), 1))
        assertNull(p.journal.pending("item:1"))
    }

    @Test
    fun aNoteForAFileSomeoneElseChangedIsDroppedAndTheRotateGoesOn() {
        val b = separateIrots().build().bytes
        val (p, _) = fresh(separateIrots())
        val plan = HeifRotate.plan(ArraySource(b), 90) as HeifRotate.Plan.InPlace
        // The note says another size: this is not the file it was made for.
        p.journal.begin(RotateJournal.Entry("item:1", b.size.toLong() + 5, plan.patches))
        assertEquals(WriteResult.DONE, run(p).result)
        assertNull(p.journal.pending("item:1"))
    }

    @Test
    fun aWriteThatCannotKeepItsNoteWritesNothing() {
        val (p, before) = fresh()
        p.journalFails = true
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertEquals(RotateText.failed(), out.message)
        assertNull(out.offer)
        assertEquals(0, p.patchCalls)
        assertTrue(p.original.readBytes().contentEquals(before))
    }

    @Test
    fun aRotateThatFinishesOrIsPutBackLeavesNoNote() {
        val (p, _) = fresh()
        assertEquals(WriteResult.DONE, run(p).result)
        assertNull(p.journal.pending("item:1"))
        val (q, _) = fresh()
        q.damageOnWrite = true
        assertEquals(WriteResult.FAILED, run(q).result)
        assertNull(q.journal.pending("item:1"))
    }

    @Test
    fun aCancelledWriteLeavesNothingToRestore() {
        val (p, before) = fresh()
        p.answer = WriteResult.CANCELLED
        val out = run(p)
        assertEquals(WriteResult.CANCELLED, out.result)
        assertEquals("", out.message)
        assertTrue(p.original.readBytes().contentEquals(before))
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

    private val junkHeic = Isobmff.box("ftyp", "heic".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(5_000) { 7 }

    private fun runAsHeicCopy(p: HeicPhone, degrees: Int = 90) = runBlocking { RotateEngine(p).rotateAsHeicCopy(heic, degrees) }

    @Test
    fun aHeicTheReaderDoesNotUnderstandIsOfferedAHeicCopyAndNothingIsMadeUntilYes() {
        // Valid ftyp, then rubbish where meta should be.
        val p = phone(junkHeic)
        p.encoderSize = nearSource(p)
        val out = run(p)
        assertEquals(WriteResult.FAILED, out.result)
        val offer = out.offer!!
        assertEquals(RotateText.OfferKind.HEIC_COPY, offer.kind)
        assertEquals("Save as HEIC copy", offer.confirm)
        assertTrue(offer.body.contains("gain map"))
        assertEquals("no encode ran before the yes", 0, p.encoderCalls.size)
        assertTrue(p.saved.isEmpty())
        assertEquals(0, p.reencodedJpeg)
        assertTrue(p.original.readBytes().contentEquals(junkHeic))
    }

    @Test
    fun aYesToTheHeicOfferEncodesAHeicCopyNearItsOldSize() {
        val p = phone(junkHeic)
        p.encoderSize = nearSource(p)
        val out = runAsHeicCopy(p)
        assertEquals(WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy as HEIC", out.message)
        assertEquals(listOf("IMG_1_rotated.heic" to "image/heic"), p.saved)
        assertTrue(RotateRules.withinCap(p.savedFiles.single().size.toLong(), p.original.length()))
        assertTrue(p.encoderCalls.size in 1..6)
        assertEquals(0, p.reencodedJpeg)
    }

    @Test
    fun everyKindOfRefusalIsOfferedNeverCopiedOnItsOwn() {
        val grouped = HeifBuilder.phone(angle = 3, exifOrientation = 6).apply {
            extraMetaChildren += Isobmff.box("grpl", Isobmff.box("altr", ByteArray(4), Isobmff.be32(1), Isobmff.be32(1), Isobmff.be32(2)))
        }.build().bytes
        val mirrored = HeifBuilder().apply {
            item(1, "hvc1", ByteArray(500) { (it * 7).toByte() }, listOf(hvcC(), ispe(4000, 3000), imir()))
        }.build().bytes
        val oddlyTurned = HeifBuilder().apply {
            val i = ispe(64, 48)
            item(1, "hvc1", ByteArray(200), listOf(i, irot(3)))
            item(2, "hvc1", ByteArray(80), listOf(i, irot(1)))
            ref("auxl", 2, 1)
        }.build().bytes
        for ((name, bytes) in listOf("group" to grouped, "mirror" to mirrored, "angles differ" to oddlyTurned, "unreadable" to junkHeic)) {
            val p = phone(bytes)
            p.encoderSize = nearSource(p)
            val out = run(p)
            assertEquals(name, WriteResult.FAILED, out.result)
            assertEquals(name, RotateText.OfferKind.HEIC_COPY, out.offer?.kind)
            assertTrue(name, p.saved.isEmpty() && p.encoderCalls.isEmpty() && p.writes.isEmpty())
            assertTrue(name, p.original.readBytes().contentEquals(bytes))
        }
    }

    @Test
    fun aHeicOfferWithoutLocationAccessSaysLocationWillNotCarry() {
        val p = phone(junkHeic, canReadLocation = false)
        assertTrue(run(p).offer!!.body.contains("location"))
    }

    @Test
    fun aHeicCopyWithoutLocationAccessSaysLocationWasNotCopied() {
        val p = phone(junkHeic, canReadLocation = false)
        p.encoderSize = nearSource(p)
        val out = runAsHeicCopy(p)
        assertEquals(WriteResult.COPIED, out.result)
        assertTrue(out.message, out.message.endsWith("Location could not be copied: the app is not allowed to read it."))
    }

    @Test
    fun aHeicWithAThumbnailAndNoExifOrientationIsTurnedLosslesslyBecauseItsGridThumbnailFollowsIrot() {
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
        val out = run(p)
        assertEquals(out.message, WriteResult.COPIED, out.result)
        assertEquals("Saved a rotated copy as HEIC", out.message)
        assertTrue("the original is not touched", p.original.readBytes().contentEquals(original))
        assertEquals("no re-encode ran", 0, p.encoderCalls.size)
        val copy = p.savedFiles.single()
        assertTrue(copy.size in original.size + 1..original.size + 64)
        assertEquals(3, angle(copy, 1))
        assertEquals(3, angle(copy, 2))
    }

    @Test
    fun aHeicWithAThumbnailAndItsOwnIrotButNoExifItemIsTurnedInPlace() {
        val (p, before) = fresh(HeifBuilder.phone(angle = 3, exifOrientation = null))
        val out = run(p)
        assertEquals(out.message, WriteResult.DONE, out.result)
        val after = p.original.readBytes()
        assertEquals(before.size, after.size)
        assertEquals(2, angle(after, 1))
        assertEquals(2, angle(after, 2))
        assertEquals(0, p.encoderCalls.size)
    }

    @Test
    fun aHeicCopyThatCannotStayNearTheSizeIsNeverSavedAsJpegWithoutAsking() {
        val p = phone(junkHeic)
        p.encoderSize = { p.original.length() * 3 }   // far over 1.3 x the source at every quality
        val out = runAsHeicCopy(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertNotNull(out.offer)
        assertEquals("Save as JPEG copy", out.offer!!.confirm)
        assertEquals(0, p.reencodedJpeg)
        assertTrue(p.saved.isEmpty())
        assertTrue(dir.listFiles()!!.none { it.name.startsWith("enc-") })
    }

    @Test
    fun withoutAnyHeicEncoderTheOfferIsTheOnlyWayOn() {
        val p = phone(junkHeic)
        val out = runAsHeicCopy(p)
        assertEquals(WriteResult.FAILED, out.result)
        assertNotNull(out.offer)
        assertEquals(0, p.reencodedJpeg)
    }

    @Test
    fun aReencodeThatTheDecoderShowsTheWrongWayIsNotSaved() {
        val p = phone(junkHeic)
        p.encoderSize = nearSource(p)
        p.lieAboutEncoderProbe = true
        val out = runAsHeicCopy(p)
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
    fun theJpegOfferStatesTheSmallerSizeOfAPhotoThatWillBeDownSampled() {
        val avif = heic.copy(name = "IMG_9.avif", mime = "image/avif", width = 7000, height = 5000)
        val head = Isobmff.box("ftyp", "avif".toByteArray(), ByteArray(4), "mif1".toByteArray()) + ByteArray(100)
        val p = phone(head, ext = "avif")
        p.budget = 48_000_000L
        val big = runBlocking { RotateEngine(p).rotateOutcome(avif, 90) }
        assertTrue(big.offer!!.body, big.offer!!.body.contains("3500 x 2500"))
        assertTrue(big.offer!!.body, big.offer!!.body.contains("7000 x 5000"))
        val small = runBlocking { RotateEngine(p).rotateOutcome(avif.copy(width = 4000, height = 3000), 90) }
        assertTrue(!small.offer!!.body.contains("smaller"))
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
