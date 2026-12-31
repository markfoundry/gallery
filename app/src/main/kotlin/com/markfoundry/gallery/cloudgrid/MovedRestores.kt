package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.freeup.FreeUpStore
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.util.concurrent.atomic.AtomicLong

/**
 * A restore puts a moved photo back on the phone: the ledger a restore writes with. The engine's last step for a file is its ledger row (the
 * new file under the object it came from); in that same step the photo's move record becomes `RESTORED` in the free-up store (one synced
 * append), so it is no longer a cloud tile of Photos. The row is written first: a kill between the two leaves the row, which the grid reads
 * too ([MovedRecords.copies]), so the photo never shows twice.
 *
 * [warn] gets a line with no name or id when the record could not be written; the restore goes on.
 */
class RestoreLedger(private val ledger: BackupLedger, private val store: () -> FreeUpStore, private val warn: (String) -> Unit) : BackupLedger by ledger {
    override fun record(target: String, record: BackupRecord) {
        ledger.record(target, record)
        if (!record.destPath.startsWith(MovedRecords.OBJECTS)) return
        epoch.incrementAndGet()
        try {
            val s = store()
            s.put(MovedRecords.restored(s.all(), target, record.destPath))
        } catch (e: Exception) {
            warn("record: the move record of a restored file could not be written, ${e.javaClass.simpleName}")
        }
    }

    companion object {
        /** Goes up with every object row a restore writes in this process: what read the ledger's rows before reads them again. */
        val epoch = AtomicLong()
    }
}
