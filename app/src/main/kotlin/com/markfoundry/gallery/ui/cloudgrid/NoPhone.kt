package com.markfoundry.gallery.ui.cloudgrid

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.Fingerprint
import com.markfoundry.sealedbucket.backup.cloud.restore.PendingFile
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneRow
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneSide
import com.markfoundry.sealedbucket.backup.cloud.restore.PublishedRow
import com.markfoundry.sealedbucket.backup.cloud.restore.RowState
import com.markfoundry.sealedbucket.backup.cloud.restore.View
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource

/**
 * The phone as the Photos grid's session sees it: no library at all. A session's first look asks which of the bucket's items are on this
 * phone, by reading the whole media library and the backup's ledger; Photos never asks that (a moved photo is a tile because its record says
 * so), so its session is given nothing to read and that look costs nothing, each time Photos comes on. It writes nothing: a restore never
 * runs in this session.
 */
internal object NoPhone : PhoneSide {
    override fun seesEverything(): Boolean = false
    override fun readsOriginals(): Boolean = false
    override fun library(): List<BackupSource> = emptyList()
    override fun sameSize(sizeBytes: Long): List<PhoneRow> = emptyList()
    override fun row(row: PhoneRow): PhoneRow? = null
    override fun hash(row: PhoneRow, view: View): Fingerprint = refuse()
    override fun freeBytes(): Long = 0
    override fun create(entry: CloudEntry): String = refuse()
    override fun look(uri: String): RowState = RowState.Gone
    override fun open(uri: String): PendingFile? = null
    override fun keepDate(uri: String, timeMs: Long): Boolean = false
    override fun publish(uri: String): PublishedRow = refuse()
    override fun delete(uri: String) = Unit

    private fun refuse(): Nothing = throw UnsupportedOperationException("the Photos grid's session reads no file of the phone")
}

/** The backup's ledger as that session sees it: no row, and nothing is written. */
internal object NoLedger : BackupLedger {
    override fun records(target: String): Map<String, BackupRecord> = emptyMap()
    override fun record(target: String, record: BackupRecord) = Unit
    override fun lastRun(target: String): BackupRun? = null
    override fun setLastRun(target: String, run: BackupRun) = Unit
    override fun skipped(target: String): Map<String, BackupSkip> = emptyMap()
    override fun skip(target: String, skip: BackupSkip) = Unit
    override fun lastFinish(target: String): BackupFinish? = null
    override fun setFinish(target: String, finish: BackupFinish) = Unit
    override fun markFinishShown(target: String, atMs: Long) = Unit
    override fun clear(target: String) = Unit
    override fun forget(target: String, key: String) = Unit
    override fun removed(target: String): Map<String, BackupRemoved> = emptyMap()
    override fun markRemoved(target: String, dest: String, atMs: Long): Int = 0
    override fun recordRemoved(target: String, removed: BackupRemoved) = Unit
    override fun unremove(target: String, dest: String): Int = 0
}
