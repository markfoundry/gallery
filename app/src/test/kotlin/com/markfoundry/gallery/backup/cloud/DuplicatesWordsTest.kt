@file:OptIn(com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.MemoryPhone
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.cloud.BucketBackupTarget
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The case of DuplicatesTest that also checks the app's words for the files it skipped (BackupMessages). */
class DuplicatesWordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private val phone = MemoryPhone()
    private val ledger = MemoryLedger()
    private var clock = 1_800_000_000_000L

    @After
    fun stop() = rig.close()

    private fun engine(target: KeyedTarget, ledger: BackupLedger = this.ledger, reader: SourceReader = phone) =
        BackupEngine(target, ledger, reader, BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }

    /** A run with "Skip files already backed up" on, as a phone's: three uploads at once and the library's index over a session of its own. */
    private fun skipping(uploads: Int = BucketBackupTarget.DEFAULT_UPLOADS) = rig.target(uploads = uploads, contents = rig.contents())

    private fun twin(id: Long, of: BackupSource, path: String = "Download/") =
        phone.add(id, name = "copy_$id.jpg", path = path, size = of.sizeBytes.toInt()).also { phone.put(id, phone.content(of.mediaId)) }

    private fun rows(l: BackupLedger = ledger) = l.records(rig.targetId)

    private fun pathOf(s: BackupSource, l: BackupLedger = ledger) = rows(l).getValue(s.key).destPath

    private fun requestsNaming(id: String) = rig.server.requests.filter { id in it.key }

    @Test
    fun aFileWhoseBytesTheBucketHoldsIsRecordedAsHeldByThatObjectAndNothingOfItIsSent() {
        val a = phone.add(1, size = 3000)
        assertEquals(1, engine(skipping()).run(listOf(a)).copied)
        val idA = rig.idOf(a)
        val b = twin(2, a)
        val heads = rig.server.requests("HEAD", "o/$idA").size
        val r = engine(skipping()).run(listOf(a, b))
        assertEquals(BackupEnd.Complete, r.end)
        assertEquals(0, r.copied)
        assertEquals(1, r.duplicates)
        assertEquals(3000L, r.duplicateBytes)
        assertEquals(0, r.remaining)
        assertEquals("one object, the first copy's", listOf("o/$idA"), rig.objectKeys())
        assertTrue("no thumbnail, no object, not even a look for its own id beyond the first", requestsNaming(rig.idOf(b)).all { it.method == "HEAD" })
        assertEquals("its row names the object that holds its bytes", "o/$idA", pathOf(b))
        assertEquals("the object was seen whole before the row was written", heads + 1, rig.server.requests("HEAD", "o/$idA").size)
        assertEquals("read once, for its hash", 1, phone.opens.count { it == 2L })
        assertEquals("no index entry is added for it: the bucket's list names the first copy only", listOf(idA), rig.indexEntries().map { it.id })
        assertEquals("1 file was already in the bucket and was skipped (3.0 KB).", BackupMessages.finish(r, "", Locale.UK, cloud = true)!!.body)
        // Backed up as the ledger is read: the next run has nothing to do, and reads nothing of it.
        val opens = phone.opens.count { it == 2L }
        val again = engine(skipping()).run(listOf(a, b))
        assertEquals(0, again.copied + again.duplicates + again.remaining)
        assertEquals(opens, phone.opens.count { it == 2L })
    }
}
