package com.markfoundry.gallery.convert

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConvertRunTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The app dying at one point: an Error, so the run's per-photo catch does not take it for a failed photo. */
    class Crash : Error()

    private class Row(var file: FileId, var trashed: Boolean = false, var pending: Boolean = false)

    /** MediaStore, the converter and one id-keyed store (an album), in memory. [crashAt] names a point and a photo. */
    private inner class FakePort(var canManage: Boolean = true) : RunPort {
        val rows = LinkedHashMap<Long, Row>()
        var nextId = 1000L
        var crashAt: String? = null
        var crashPhoto: Long = -1
        var free = 100_000_000_000L
        val kept = HashMap<Long, SkipReason>()

        /** What the decoder would say about a photo (width, height, has a gain map): the choices of the run's options are judged on it as the converter does. */
        val decoded = HashMap<Long, Triple<Int, Int, Boolean>>()

        /** The frame size each converted photo was encoded at. */
        val encodedAt = HashMap<Long, Pair<Int, Int>>()
        val refusePublish = HashSet<Long>()
        val badVerify = HashSet<Long>()
        var throwOn: Long = -1

        /** The stores that fail to take a photo over, by the photo's JPG id (the names [RunPort.remap] answers with). */
        val failingStores = HashMap<Long, List<String>>()

        /** The album: id to the file it was added as ([AlbumRemap] semantics: only a matching file moves). */
        val album = LinkedHashMap<Long, FileId>()
        var remapCalls = 0

        private fun point(name: String, id: Long) {
            if (crashAt == name && crashPhoto == id) {
                crashAt = null
                throw Crash()
            }
        }

        fun addJpg(id: Long, size: Long = 4_000_000): Planned {
            val f = FileId("IMG_$id.jpg", "DCIM/Camera/", size)
            rows[id] = Row(f)
            album[id] = f
            return Planned(id, f, 4000, 3000, 1_700_000_000_000L, favorite = false)
        }

        override fun current(id: Long): FileId? = rows[id]?.takeIf { !it.trashed && !it.pending }?.file

        override fun convert(p: Planned, preset: QualityPreset, quality: Int, allow: Allow, out: File): PhotoConverter.Outcome {
            if (p.sourceId == throwOn) throw IllegalStateException("codec died")
            kept[p.sourceId]?.let { return PhotoConverter.Outcome.Kept(it) }
            var (w, h) = p.width to p.height
            decoded[p.sourceId]?.let { (dw, dh, gain) ->
                when (val plan = PreparePlan.frame(dw, dh, gain, allow, exif = null)) {
                    is PreparePlan.Frame.Kept -> return PhotoConverter.Outcome.Kept(plan.reason)
                    is PreparePlan.Frame.Go -> { w = plan.width; h = plan.height }
                }
            }
            encodedAt[p.sourceId] = w to h
            out.writeBytes(ByteArray((p.file.size / 2000).toInt()))
            point("converted", p.sourceId)
            return PhotoConverter.Outcome.Ready(out, quality, 0.99, w, h, portrait = false)
        }

        override fun publish(p: Planned, heic: File, onInserted: (Long) -> Unit): HeicLibrary.Published? {
            val id = nextId++
            val f = FileId(p.file.name.substringBeforeLast('.') + ".heic", p.file.path, heic.length() * 1000)
            rows[id] = Row(f, pending = true)
            point("inserted-before-journal", p.sourceId)
            onInserted(id)
            point("inserted", p.sourceId)
            if (p.sourceId in refusePublish) {
                rows.remove(id)
                return null
            }
            rows.getValue(id).pending = false
            point("published-before-journal", p.sourceId)
            return HeicLibrary.Published(id, f, 1_800_000_000L)
        }

        override fun verify(id: Long, width: Int, height: Int): Boolean =
            rows[id]?.file?.name?.removePrefix("IMG_")?.substringBefore('.')?.toLongOrNull() !in badVerify

        override fun delete(id: Long): Boolean {
            rows.remove(id)
            return true
        }

        override fun trashed(id: Long): Boolean? = rows[id]?.trashed

        override fun freeBytes(): Long = free

        override val canTrash: Boolean get() = canManage

        override fun trash(ids: Collection<Long>): Set<Long> {
            ids.forEach { rows[it]?.trashed = true }
            ids.forEach { point("trashed-before-journal", it) }
            return ids.filterTo(HashSet()) { rows[it]?.trashed == true }
        }

        override fun remap(changes: List<IdChange>): List<String> {
            remapCalls++
            for (c in changes) {
                if (album[c.oldId] == c.old) {
                    album.remove(c.oldId)
                    album[c.newId] = c.new
                }
                point("remapped-before-journal", c.oldId)
            }
            return changes.flatMap { failingStores[it.oldId] ?: failingStores[it.newId] ?: emptyList() }.distinct()
        }

        fun heicOf(jpgId: Long): Long? = rows.entries.firstOrNull { (_, r) -> r.file.name == "IMG_$jpgId.heic" }?.key
    }

    private val options = RunOptions(QualityPreset.HIGH, includePortraits = true, onlyOlderThanWeek = false, onlyWhileCharging = false)

    private fun journal() = ConvertJournal(File(tmp.root, "journal.jsonl"))

    private fun start(port: FakePort, vararg ids: Long): ConvertJournal {
        val planned = ids.map { port.addJpg(it) }
        val j = journal()
        j.begin("r1", 1L, options, planned)
        j.quality(70)
        return j
    }

    private fun runOf(j: ConvertJournal, port: FakePort) = ConvertRun(j, port, tmp.newFolder(), now = { 5L })

    @Test
    fun everyPhotoEndsAsAHeicWithItsJpgInTrash() {
        val port = FakePort()
        val j = start(port, 1, 2, 3)
        val seen = ArrayList<ConvertRun.Progress>()
        val run = runOf(j, port)
        assertEquals(ConvertRun.End.DONE, run.run({ false }) { seen += it })
        val state = j.load()!!
        assertTrue(state.ended)
        for (id in listOf(1L, 2L, 3L)) {
            val heic = port.heicOf(id)!!
            assertEquals(Step.TRASHED, state.entries.getValue(id).step)
            assertEquals(heic, state.entries.getValue(id).newId)
            assertTrue(port.rows.getValue(id).trashed)
            // The album holds the HEIC, as the file it is.
            assertNull(port.album[id])
            assertEquals("IMG_$id.heic", port.album.getValue(heic).name)
        }
        assertEquals(listOf(1, 2, 3), seen.map { it.done })
        assertEquals(3 * 2_000_000L, seen.last().savedBytes)
        // No temp HEIC is left behind.
        assertTrue(tmp.root.walkTopDown().none { it.name.endsWith(".heic") })
    }

    @Test
    fun aPhotoWhoseTagsCouldNotBeMovedKeepsItsJpgOutOfTrashAndItsHeicIsTakenBack() {
        val port = FakePort()
        val j = start(port, 1, 2)
        // The tags store (unreadable, or its write failed) refuses photo 1 only.
        port.failingStores[1] = listOf("tags")
        assertEquals(ConvertRun.End.DONE, runOf(j, port).run({ false }))
        val state = j.load()!!
        assertEquals(Step.KEPT, state.entries.getValue(1).step)
        assertEquals(SkipReason.NOT_SAVED, state.entries.getValue(1).reason)
        assertFalse("the JPG with the tags stays", port.rows.getValue(1).trashed)
        assertNull("no HEIC is left beside it", port.heicOf(1))
        // Everything else that follows the photo is back on the JPG.
        assertEquals("IMG_1.jpg", port.album.getValue(1).name)
        // The other photo converts as usual.
        assertEquals(Step.TRASHED, state.entries.getValue(2).step)
        assertTrue(port.rows.getValue(2).trashed)
    }

    @Test
    fun withoutMediaManagementTheJpgsWaitForTheTrashDialog() {
        val port = FakePort(canManage = false)
        val j = start(port, 1, 2)
        assertEquals(ConvertRun.End.DONE, runOf(j, port).run({ false }))
        val state = j.load()!!
        assertEquals(listOf(1L, 2L), state.waitingForTrash().map { it.sourceId })
        assertFalse(port.rows.getValue(1).trashed)
        // The user allowed it in the system dialog; the next run (or the screen) notes it.
        port.rows.getValue(1).trashed = true
        runOf(j, port).recover(j.load()!!)
        assertEquals(Step.TRASHED, j.load()!!.entries.getValue(1).step)
        assertEquals(Step.REMAPPED, j.load()!!.entries.getValue(2).step)
    }

    @Test
    fun photosThatStayAreNotedWithTheirReason() {
        val port = FakePort()
        val j = start(port, 1, 2, 3, 4, 5)
        port.kept[1] = SkipReason.MOTION_PHOTO
        port.refusePublish += 2
        port.badVerify += 3
        port.rows.remove(4L)
        port.throwOn = 5
        assertEquals(ConvertRun.End.DONE, runOf(j, port).run({ false }))
        val state = j.load()!!
        assertEquals(SkipReason.MOTION_PHOTO, state.entries.getValue(1).reason)
        assertEquals(SkipReason.NOT_SAVED, state.entries.getValue(2).reason)
        assertEquals(SkipReason.FAILED_CHECK, state.entries.getValue(3).reason)
        assertEquals(SkipReason.GONE, state.entries.getValue(4).reason)
        assertEquals(SkipReason.NOT_SAVED, state.entries.getValue(5).reason)
        assertTrue(state.entries.values.all { it.step == Step.KEPT })
        // Nothing of ours is left in the library, and the JPGs are where they were.
        assertTrue(port.rows.values.none { it.file.name.endsWith(".heic") })
        assertTrue(listOf(1L, 2L, 3L, 5L).all { port.rows[it]?.trashed == false })
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), port.album.keys)
    }

    /** The app dies at each point in turn; the next run must end with exactly one HEIC per photo and the album right. */
    @Test
    fun aCrashAtAnyStepIsPutRightByTheNextRun() {
        val points = listOf(
            "converted", "inserted-before-journal", "inserted", "published-before-journal", "remapped-before-journal", "trashed-before-journal",
        )
        for (manage in listOf(true, false)) for (point in points) {
            tmp.root.listFiles()?.forEach { it.deleteRecursively() }
            val port = FakePort(canManage = manage)
            val j = start(port, 1, 2, 3)
            port.crashAt = point
            port.crashPhoto = 2
            val first = runCatching { runOf(j, port).run({ false }) }
            if (port.crashAt == null) assertTrue("$point: should have crashed", first.exceptionOrNull() is Crash)
            assertEquals("$point", ConvertRun.End.DONE, runOf(j, port).run({ false }))
            val state = j.load()!!
            for (id in listOf(1L, 2L, 3L)) {
                val heics = port.rows.values.count { it.file.name == "IMG_$id.heic" }
                val label = "$point manage=$manage photo $id"
                // A row inserted before its id reached the journal is the one orphan allowed: still hidden (pending),
                // so it never shows, and MediaStore removes it after a week.
                val orphans = if (point == "inserted-before-journal" && id == 2L) 1 else 0
                assertEquals(label, 1 + orphans, heics)
                val heic = port.rows.entries.first { (_, r) -> r.file.name == "IMG_$id.heic" && !r.pending }.key
                val e = state.entries.getValue(id)
                assertEquals(label, if (manage) Step.TRASHED else Step.REMAPPED, e.step)
                assertEquals(label, heic, e.newId)
                assertEquals(label, setOf(heic), port.album.keys.filter { port.album[it]!!.name.startsWith("IMG_$id.") }.toSet())
                assertEquals(label, manage, port.rows.getValue(id).trashed)
            }
        }
    }

    @Test
    fun aStoppedRunResumesWhereItWas() {
        val port = FakePort()
        val j = start(port, 1, 2, 3, 4)
        var n = 0
        assertEquals(ConvertRun.End.STOPPED, runOf(j, port).run({ n++ >= 2 }))
        assertFalse(j.load()!!.ended)
        assertEquals(2, j.load()!!.converted().size)
        assertEquals(ConvertRun.End.DONE, runOf(j, port).run({ false }))
        assertEquals(4, j.load()!!.converted().size)
        assertEquals(4, port.rows.values.count { it.file.name.endsWith(".heic") })
    }

    @Test
    fun aFullPhoneStopsTheRunBeforeAnythingIsWritten() {
        val port = FakePort()
        val j = start(port, 1, 2)
        port.free = SpaceEstimate.FREE_MARGIN
        assertEquals(ConvertRun.End.NO_SPACE, runOf(j, port).run({ false }))
        assertEquals(2, j.load()!!.todo().size)
        assertTrue(port.rows.values.none { it.file.name.endsWith(".heic") })
    }

    @Test
    fun aPhotoThatNeedsAChoiceIsKeptUnlessTheRunWasStartedWithIt() {
        val port = FakePort()
        val planned = listOf(1L, 2L, 3L, 4L).map { port.addJpg(it) }
        port.decoded[1] = Triple(4001, 3000, false) // odd
        port.decoded[2] = Triple(4000, 3000, false) // plain
        port.decoded[3] = Triple(4000, 3000, true) // gain map
        port.decoded[4] = Triple(4001, 3001, true) // both
        // Trim off, Ultra HDR off: only the plain photo goes.
        val off = journal()
        off.begin("r1", 1L, options.copy(trimOddSizes = false, includeUltraHdr = false), planned)
        off.quality(70)
        assertEquals(ConvertRun.End.DONE, runOf(off, port).run({ false }))
        val offKept = off.load()!!.kept().associate { it.sourceId to it.reason }
        assertEquals(mapOf(1L to SkipReason.ODD_SIZE, 3L to SkipReason.ULTRA_HDR, 4L to SkipReason.ULTRA_HDR), offKept)
        assertEquals(mapOf(2L to (4000 to 3000)), port.encodedAt)
    }

    @Test
    fun theOptionsOfTheRunReachTheConverterAsTheyWere() {
        val port = FakePort()
        val planned = listOf(1L, 3L, 4L).map { port.addJpg(it) }
        port.decoded[1] = Triple(4001, 3000, false)
        port.decoded[3] = Triple(4000, 3000, true)
        port.decoded[4] = Triple(4001, 3001, true)
        val on = journal()
        on.begin("r1", 1L, options.copy(trimOddSizes = true, includeUltraHdr = true), planned)
        on.quality(70)
        assertEquals(ConvertRun.End.DONE, runOf(on, port).run({ false }))
        assertTrue(on.load()!!.kept().isEmpty())
        // The odd ones went in as their even region (one pixel row or column), the rest untouched.
        assertEquals(mapOf(1L to (4000 to 3000), 3L to (4000 to 3000), 4L to (4000 to 3000)), port.encodedAt)
        // Trim on but Ultra HDR off: the gain map photos stay, the odd one goes.
        val port2 = FakePort()
        val planned2 = listOf(1L, 3L).map { port2.addJpg(it) }
        port2.decoded[1] = Triple(4001, 3000, false)
        port2.decoded[3] = Triple(4000, 3000, true)
        val j2 = ConvertJournal(File(tmp.newFolder(), "journal.jsonl"))
        j2.begin("r2", 1L, options.copy(trimOddSizes = true, includeUltraHdr = false), planned2)
        j2.quality(70)
        assertEquals(ConvertRun.End.DONE, runOf(j2, port2).run({ false }))
        assertEquals(mapOf(3L to SkipReason.ULTRA_HDR), j2.load()!!.kept().associate { it.sourceId to it.reason })
        assertEquals(mapOf(1L to (4000 to 3000)), port2.encodedAt)
    }

    @Test
    fun noJournalNoRun() {
        assertEquals(ConvertRun.End.NO_RUN, runOf(journal(), FakePort()).run({ false }))
    }
}
