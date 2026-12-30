package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server.Stored
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The weekly check against a bucket whose files are not what a writer makes: lines that are no entries, names that are no ids, a head read that is about
 * another object. Each is counted or left alone as the spec says (section 5), and none of them is read as if it were ours.
 */
class CloudReaderChecksTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L
    private val day = 24L * 3_600_000

    @After
    fun stop() = rig.close()

    private fun engine(target: BucketBackupTarget = rig.target()) = BackupEngine(target, ledger, phone, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    private fun entry(n: Int) = CloudEntry("%064x".format(n), "IMG_$n.jpg", "DCIM/", "image/jpeg", 10, 1_700_000_000_000, 0, 4000, 3000, false, null, true, 1_735_300_000_000)

    private fun putSegment(seq: Int, plain: ByteArray) {
        val name = "%032x".format(seq)
        rig.server.objects["x/$name"] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
    }

    private fun check(): BucketBackupTarget {
        val target = rig.target()
        target.preflight()
        target.prepare(0)
        return target
    }

    @Test
    fun everyDamagedLineOfASegmentThatOpensIsCountedAndTheLinesOfAReplacedSegmentAreNot() {
        putSegment(1, CloudEntry.segment(1, listOf(entry(1))) + "\nnot json\n{\"id\":5}\n\u00A0".toByteArray())
        // An object nothing names and that does not open (it may be the file of a damaged line): while there is one, the damage is said.
        rig.server.objects["o/" + "%064x".format(77)] = Stored(ByteArray(5000) { 3 }, emptyMap())
        val target = check()
        assertEquals("three lines are no entries (a no-break space is content, not blank)", 3, target.damagedCount())
        assertEquals("what the next run's words say is what the check wrote down", 3, rig.state().damagedSegments())
        // A later segment that replaces it stands in for it: its lines are not read, so they are not counted.
        putSegment(2, CloudEntry.segment(2, listOf(entry(2)), replaces = listOf(1)))
        rig.state().setReconciled(0, 1, emptyList(), 0)
        assertEquals(0, check().damagedCount())
        // A segment that does not open at all is still one damaged segment, and its lines are not counted on top of that.
        putSegment(3, CloudEntry.lines(listOf(entry(3))) + "\nnot json".toByteArray())
        rig.state().setReconciled(0, 1, emptyList(), 0)
        assertEquals(1, check().damagedCount())
    }

    @Test
    fun anObjectWhoseNameIsNotAnIdIsCountedAsAStrayAndNeverReadOrAdopted() {
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        // The index and journal are gone, so the weekly check reads every object under o/ that the listing names: the strays must not be among them.
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        val id = rig.idOf(a)
        val ours = rig.server.objects.getValue("o/$id")
        val strayNames = listOf("o/" + id.uppercase(), "o/" + id.dropLast(1), "o/" + id + "0", "o/readme.txt", "o/$id.tmp")
        for (name in strayNames) rig.server.objects[name] = ours
        val thumb = rig.server.objects.getValue("t/$id")
        for (name in listOf("t/" + id.uppercase(), "t/notes")) rig.server.objects[name] = thumb
        rig.server.objects["x/Readme"] = ours
        rig.nowMs += 8 * day
        val target = rig.target()
        engine(target).run(emptyList())
        assertEquals(BucketBackupTarget.Strays(segments = 1, objects = strayNames.size, thumbnails = 2), CoreKit.strays(target))
        assertEquals("only the real object is adopted", listOf(id), rig.indexEntries().map { it.id })
        assertTrue("a stray is never read: ${rig.server.requests.map { it.key }}", rig.server.requests("GET").none { it.key in strayNames || it.key.startsWith("t/") || it.key == "x/Readme" })
        // Nothing is wrong with the list: strays are a warning, not damage.
        assertEquals(0, target.damagedCount())
    }

    @Test
    fun shareManifestsUnderSAreNeitherListedNorReadNorStrays() {
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        // Manifests of links (spec/WEB_SHARING.md section 3) sit beside o/, t/ and x/; a version 1 reader never lists that folder.
        for (n in 1..3) rig.server.objects["s/" + "%032x".format(n)] = rig.server.objects.getValue("o/" + rig.idOf(a))
        rig.server.objects["s/readme"] = Stored(ByteArray(3), emptyMap())
        rig.nowMs += 8 * day
        rig.server.requests.clear()
        val target = rig.target()
        engine(target).run(emptyList())
        assertTrue("the weekly check ran", rig.server.requests.any { it.param("prefix") == "o%2F" })
        assertEquals(BucketBackupTarget.Strays(segments = 0, objects = 0, thumbnails = 0), CoreKit.strays(target))
        assertTrue("s/ is never listed or read: ${rig.server.requests}", rig.server.requests.none { it.key.startsWith("s/") || it.param("prefix")?.startsWith("s") == true })
        assertEquals(listOf(rig.idOf(a)), rig.indexEntries().map { it.id })
        assertEquals(0, target.damagedCount())
    }

    @Test
    fun aHeadReadThatSaysAnotherTotalThanTheObjectsOwnLengthIsNotReadAsTheObject() {
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        rig.nowMs += 8 * day
        rig.server.contentRangeTotalShift = 1
        engine().run(emptyList())
        assertTrue("an answer about an object of another length is not this object's block: nothing is adopted", rig.indexEntries().isEmpty())
        rig.server.contentRangeTotalShift = 0
        rig.nowMs += 8 * day
        engine().run(emptyList())
        assertEquals("the same object is adopted once the answer is about it", listOf(rig.idOf(a)), rig.indexEntries().map { it.id })
    }

    @Test
    fun anObjectWhoseMetadataBlockIsNotValidUtf8IsLeftAloneByTheCheckAndNotAdoptedWithAReplacementCharacterInItsName() {
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        val id = rig.idOf(a)
        val key = "o/$id"
        val whole = rig.server.objects.getValue(key).bytes
        val json = rig.openMeta(id).blockJson()
        // The same block with one byte of the name that no UTF-8 text has: it opens (it is sealed under the right key) but its text is damage.
        val at = String(json, Charsets.UTF_8).indexOf("\"n\":\"") + 5
        val broken = json.copyOf().also { it[at] = 0xFF.toByte() }
        val header = whole.copyOf(CloudFormat.HEADER)
        val block = JcaKit.sealMeta(rig.master, CloudKeys.fromHex(id)!!, header, broken)
        assertEquals(CloudFormat.META_BLOCK, block.size)
        val crafted = whole.copyOf().also { block.copyInto(it, CloudFormat.HEADER) }
        rig.server.objects[key] = Stored(crafted, emptyMap())
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        rig.nowMs += 8 * day
        engine().run(emptyList())
        assertEquals("the block's text is not UTF-8: nothing is made of it", emptyList<String>(), rig.indexEntries().map { it.id })
    }

    @Test
    fun aStrayNameDoesNotTakeAPlaceInTheChecksBatchOrMoveItsCursor() {
        val a = phone.add(1, size = 300)
        engine().run(listOf(a))
        rig.server.objects.keys.removeAll { it.startsWith("x/") }
        rig.journal.delete()
        // Names that sort before every id: with room for one object, the first run must still reach ours, and the check is done.
        for (name in listOf("o/!!first", "o/!!second")) rig.server.objects[name] = rig.server.objects.getValue("o/${rig.idOf(a)}")
        rig.nowMs += 8 * day
        engine(rig.target(adoptAtMost = 1)).run(emptyList())
        assertEquals(listOf(rig.idOf(a)), rig.indexEntries().map { it.id })
        assertEquals("nothing is left to do, so the weekly pause starts", rig.nowMs, rig.state().reconciledAtMs())
    }
}
