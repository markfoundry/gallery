package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.BackupFinishCodec
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.ffi.HostException
import com.markfoundry.sealedbucket.ffi.LedgerPort
import com.markfoundry.sealedbucket.domain.BackupRecord as Record
import com.markfoundry.sealedbucket.domain.BackupRemoved as Removed
import com.markfoundry.sealedbucket.domain.BackupRun as Run
import com.markfoundry.sealedbucket.domain.BackupSkip as Skip
import com.markfoundry.sealedbucket.ffi.BackupRecord as EngineRecord
import com.markfoundry.sealedbucket.ffi.BackupRemoved as EngineRemoved
import com.markfoundry.sealedbucket.ffi.BackupRun as EngineRun
import com.markfoundry.sealedbucket.ffi.BackupSkip as EngineSkip

/**
 * The phone's backup ledger as the engine's port. The run's finish crosses as the bytes of [BackupFinishCodec] (the engine writes the
 * same JSON), so a finish the engine saved reads back in the app as before.
 *
 * The reads ([records], [skipped], [removed], [lastRun], [lastFinish]) fail on purpose ([PortFailed], no text of the ledger's): the engine call then
 * ends with an error, where an empty answer would make it upload everything again, a deleted file included. A write without a declared error that
 * fails is dropped and logged by kind; [record] and the three writes of the removed rows ([markRemoved], [recordRemoved], [unremove]) say
 * [HostException.Full] for [LedgerFull] or a ledger with no room, else [HostException.Failed].
 */
internal class LedgerPortOf(private val ledger: BackupLedger, private val log: CoreLog) : LedgerPort {
    override fun records(target: String): List<EngineRecord> = guarded { ledger.records(target).values.map { it.engine() } }

    override fun record(target: String, record: EngineRecord) = written {
        ledger.record(target, Record(record.key, record.sizeBytes, record.modifiedMs, record.destPath, record.atMs, record.sha256, record.copyTag))
    }

    override fun lastRun(target: String): EngineRun? = guarded { ledger.lastRun(target)?.let { EngineRun(it.finishedMs, it.copied, it.bytes, it.failed, it.complete) } }

    override fun setLastRun(target: String, run: EngineRun) = dropped("setLastRun") {
        ledger.setLastRun(target, Run(run.finishedMs, run.copied, run.bytes, run.failed, run.complete))
    }

    override fun skipped(target: String): List<EngineSkip> =
        guarded { ledger.skipped(target).values.map { EngineSkip(it.key, it.sizeBytes, it.modifiedMs, it.reason, it.atMs) } }

    override fun skip(target: String, skip: EngineSkip) = dropped("skip") {
        ledger.skip(target, Skip(skip.key, skip.sizeBytes, skip.modifiedMs, skip.reason, skip.atMs))
    }

    override fun lastFinish(target: String): ByteArray? = guarded { ledger.lastFinish(target)?.let { BackupFinishCodec.encode(it).toByteArray(Charsets.UTF_8) } }

    override fun setFinish(target: String, finish: ByteArray) = dropped("setFinish") {
        val read = BackupFinishCodec.decode(String(finish, Charsets.UTF_8), target)
        if (read == null) log.w(TAG, "setFinish: the engine's finish does not read, not saved") else ledger.setFinish(target, read)
    }

    override fun markFinishShown(target: String, atMs: Long) = dropped("markFinishShown") { ledger.markFinishShown(target, atMs) }

    /** A ledger that cannot say is taken to have room: the write itself then says whether it fits. */
    override fun hasRoom(): Boolean = !roomless()

    override fun clear(target: String) = dropped("clear") { ledger.clear(target) }

    override fun forget(target: String, key: String) = dropped("forget") { ledger.forget(target, key) }

    override fun removed(target: String): List<EngineRemoved> =
        guarded { ledger.removed(target).values.map { EngineRemoved(it.key, it.sizeBytes, it.modifiedMs, it.destPath, it.atMs, it.again) } }

    override fun markRemoved(target: String, dest: String, atMs: Long): Int = written { ledger.markRemoved(target, dest, atMs) }

    override fun recordRemoved(target: String, removed: EngineRemoved) = written {
        ledger.recordRemoved(target, Removed(removed.key, removed.sizeBytes, removed.modifiedMs, removed.destPath, removed.atMs, removed.again))
    }

    override fun unremove(target: String, dest: String): Int = written { ledger.unremove(target, dest) }

    /** A write with a declared error: a full ledger is [HostException.Full], any other refusal [HostException.Failed] by its kind. */
    private inline fun <T> written(write: () -> T): T = try {
        write()
    } catch (_: LedgerFull) {
        throw HostException.Full()
    } catch (e: RuntimeException) {
        throw if (roomless()) HostException.Full() else HostException.Failed(e.javaClass.simpleName)
    }

    private fun roomless(): Boolean = try {
        !ledger.hasRoom()
    } catch (_: Throwable) {
        false
    }

    private inline fun dropped(what: String, write: () -> Unit) {
        try {
            write()
        } catch (e: Throwable) {
            try {
                log.w(TAG, "$what: the ledger refused the write, ${e.javaClass.simpleName}")
            } catch (_: Throwable) {
                // The log failed too: nothing else to do.
            }
        }
    }

    private fun Record.engine() = EngineRecord(key, sizeBytes, modifiedMs, destPath, atMs, sha256, copyTag)

    private companion object {
        const val TAG = "LedgerPort"
    }
}
