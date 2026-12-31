package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip

/**
 * A [BackupLedger] that asks [open] for the real one at its first question, once, and not when it is made ([BackupStores.ledgerOnUse]). Every
 * member is passed on, [hasRoom] too: its default would say yes for a ledger that has no room.
 */
internal class LedgerOnUse(open: () -> BackupLedger) : BackupLedger {
    private val ledger by lazy(open)

    override fun records(target: String): Map<String, BackupRecord> = ledger.records(target)

    override fun record(target: String, record: BackupRecord) = ledger.record(target, record)

    override fun lastRun(target: String): BackupRun? = ledger.lastRun(target)

    override fun setLastRun(target: String, run: BackupRun) = ledger.setLastRun(target, run)

    override fun skipped(target: String): Map<String, BackupSkip> = ledger.skipped(target)

    override fun skip(target: String, skip: BackupSkip) = ledger.skip(target, skip)

    override fun lastFinish(target: String): BackupFinish? = ledger.lastFinish(target)

    override fun setFinish(target: String, finish: BackupFinish) = ledger.setFinish(target, finish)

    override fun markFinishShown(target: String, atMs: Long) = ledger.markFinishShown(target, atMs)

    override fun hasRoom(): Boolean = ledger.hasRoom()

    override fun clear(target: String) = ledger.clear(target)

    override fun forget(target: String, key: String) = ledger.forget(target, key)

    override fun removed(target: String): Map<String, BackupRemoved> = ledger.removed(target)

    override fun markRemoved(target: String, dest: String, atMs: Long): Int = ledger.markRemoved(target, dest, atMs)

    override fun recordRemoved(target: String, removed: BackupRemoved) = ledger.recordRemoved(target, removed)

    override fun unremove(target: String, dest: String): Int = ledger.unremove(target, dest)
}
