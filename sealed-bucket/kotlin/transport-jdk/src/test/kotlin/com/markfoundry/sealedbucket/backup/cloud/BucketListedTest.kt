package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.net.FakeS3Server.Fault
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [KeyedTarget.listed]: after a run, whether the bucket's index lists every file it was sent. An upload whose entry is only in this device's journal is
 * in the bucket and cannot be found by a restore, so a host that is about to rely on a copy asks this and not the run's ending.
 */
class BucketListedTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L

    @After
    fun stop() = rig.close()

    private fun run(target: KeyedTarget, ids: LongRange) =
        BackupEngine(target, ledger, { s -> synchronized(phone) { phone.open(s) } }, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(ids.map { phone.add(it, size = 700 + it.toInt()) })

    @Test
    fun aRunWhoseIndexReachedTheBucketIsListed() {
        val target = rig.target()
        assertEquals(3, run(target, 1L..3L).copied)
        assertTrue(target.listed())
        assertEquals(3, rig.segmentEntries().size)
    }

    @Test
    fun aRunWhoseSegmentCouldNotBeStoredIsNotListedAndIsOnceItCanBe() {
        var refusing = true
        rig.server.inject(times = 10_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method == "PUT" && it.key.startsWith("x/") }
        val target = rig.target()
        val r = run(target, 1L..3L)
        assertEquals("the run's ending does not say it", BackupEnd.Complete, r.end)
        assertEquals(3, r.copied)
        assertFalse(target.listed())
        assertTrue(rig.segments().isEmpty())
        assertEquals(3, rig.journalEntries().size)
        // Asked again once the bucket takes the segment: it is stored by the question itself, with nothing uploaded again.
        refusing = false
        val originals = rig.server.objects.keys.count { it.startsWith("o/") }
        assertTrue(target.listed())
        assertEquals(3, rig.segmentEntries().size)
        assertTrue(rig.journalEntries().isEmpty())
        assertEquals(originals, rig.server.objects.keys.count { it.startsWith("o/") })
    }

    @Test
    fun aJournalThatCannotBeReadIsNotListedAndIsStoredWholeOnceItCanBe() {
        var refusing = true
        rig.server.inject(times = 10_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method == "PUT" && it.key.startsWith("x/") }
        run(rig.target(), 1L..3L)
        refusing = false
        assertEquals(3, rig.journalEntries().size)
        assertTrue(rig.journal.setReadable(false))
        assumeFalse(rig.journal.canRead())
        // After a restart the journal cannot be read: its three entries are not known, and that is not "nothing waits".
        val later = rig.target()
        try {
            assertFalse("an unread journal is not an empty one", later.listed())
            assertFalse(later.listed())
            assertTrue("nothing was stored from a journal that was not read", rig.segments().isEmpty())
        } finally {
            assertTrue(rig.journal.setReadable(true))
        }
        assertEquals("no entry was dropped meanwhile", 3, rig.journalEntries().size)
        assertTrue(later.listed())
        assertEquals(3, rig.segmentEntries().size)
        assertTrue(rig.journalEntries().isEmpty())
    }

    @Test
    fun aNewTargetAfterARestartStoresTheJournalWhenAskedWithoutARun() {
        var refusing = true
        rig.server.inject(times = 10_000, fault = Fault.Status(500, "InternalError")) { refusing && it.method == "PUT" && it.key.startsWith("x/") }
        run(rig.target(), 1L..2L)
        refusing = false
        val later = rig.target()
        assertTrue("it looks at the bucket, then stores what the journal holds", later.listed())
        assertEquals(2, rig.segmentEntries().size)
    }
}
