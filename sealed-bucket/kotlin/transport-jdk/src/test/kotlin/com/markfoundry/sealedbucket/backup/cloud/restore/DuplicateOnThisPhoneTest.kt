package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupEngine
import com.markfoundry.sealedbucket.backup.FileStat
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.backup.SourceReader
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import com.markfoundry.sealedbucket.domain.BackupArrangement
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.ZoneId
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * spec/DEDUP.md 3.6: a file a run recorded as held by another phone's object is "already on this phone" for that object, through the ledger
 * (tier A) with no read, so the library marks it and a restore skips it.
 */
class DuplicateOnThisPhoneTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }
    private var clock = 1_800_000_000_000L

    @After
    fun stop() = rig.close()

    /** [phone]'s files as a backup reads them, with the size and time the library gives (and a generation that never moves: nothing is written). */
    private fun readerOf(phone: FakeRestorePhone) = object : SourceReader {
        override fun open(source: BackupSource): InputStream? = phone.items[source.mediaId]?.let { ByteArrayInputStream(it.bytes) }

        override fun stat(source: BackupSource): FileStat? = phone.items[source.mediaId]?.row?.let { FileStat(it.sizeBytes, it.modifiedMs, 1) }
    }

    private fun backup(phone: FakeRestorePhone, ledger: MemoryLedger) =
        BackupEngine(rig.target(contents = rig.contents()), ledger, readerOf(phone), BackupArrangement.BY_DATE, ZoneId.of("UTC")) { clock++ }.run(phone.sources())

    @Test
    fun aDuplicateRowShowsTheOtherPhonesObjectAsOnThisPhoneWithNoRead() {
        val bytes = Random(5).nextBytes(6_000)
        val first = FakeRestorePhone()
        first.add("IMG_1.jpg", bytes, modifiedMs = 1_700_000_000_000)
        assertEquals(1, backup(first, MemoryLedger()).copied)
        val entry = rig.indexEntries().single()

        // This phone got the photo by a cable: another folder and time, so another id.
        val phone = FakeRestorePhone()
        phone.add("IMG_1.jpg", bytes, folder = "DCIM/FromIphone/", modifiedMs = 1_760_000_000_000)
        val ledger = MemoryLedger()
        assertEquals(1, backup(phone, ledger).duplicates)
        val records = ledger.records(rig.targetId)
        val idOf: (BackupSource) -> String = { CloudKeys.hex(rig.keys.id(it.key, it.sizeBytes, it.modifiedMs)) }
        val match = LocalMatch(phone, records, idOf)
        assertTrue("the library's mark", match.isHereCheaply(entry.id))
        assertEquals(Found.Here("DCIM/FromIphone/", How.LEDGER), match.find(entry))
        assertTrue("the ledger tier reads no file", phone.reads.isEmpty())
    }
}
