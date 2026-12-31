package com.markfoundry.gallery.backup

import android.content.ContentValues
import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.os.StatFs
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupFinishCodec
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.shownIfWrittenAt
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip
import java.io.File

/**
 * The backup ledger on disk: one SQLite file in the app's no-backup folder (`noBackupFilesDir/backup-ledger.db`). A row
 * per file copied (what it was on this phone and where it went) and one per destination for the last run. It is written
 * one file at a time, as each copy is verified, so a run that dies loses at most the file it was on.
 *
 * A write the phone has no room for ([SQLiteException]) is a [LedgerFull], which ends the run: the engine never sees
 * a database exception.
 *
 * The ledger holds no photos and no copy of any file: names, sizes, times and destination paths. Losing it costs only a
 * look at the destination next run, which finds the files already there ([BackupEngine]).
 */
class SqliteBackupLedger(context: Context) : BackupLedger {
    private val app = context.applicationContext
    private val file = File(app.noBackupFilesDir, FILE_NAME)
    private var helper: Helper? = null

    private inner class Helper : SQLiteOpenHelper(app, file.path, null, SCHEMA, DefaultDatabaseErrorHandler()) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(LedgerSql.CREATE_COPIED)
            db.execSQL(
                """CREATE TABLE runs (
                    target TEXT PRIMARY KEY, finished INTEGER NOT NULL, copied INTEGER NOT NULL, bytes INTEGER NOT NULL,
                    failed INTEGER NOT NULL, complete INTEGER NOT NULL
                )""",
            )
            createSkipped(db)
            createFinish(db)
            db.execSQL(LedgerSql.CREATE_REMOVED)
        }

        private fun createFinish(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS finish (target TEXT PRIMARY KEY, json TEXT NOT NULL)")
        }

        private fun createSkipped(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS skipped (
                    target TEXT NOT NULL, key TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
                    reason TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (target, key)
                )""",
            )
        }

        // A later change adds a migration here and never drops what was copied.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                createSkipped(db)
                createFinish(db)
            }
            // The rows from before keep no hash and no tag (NULL): nothing is worked out for them afterwards.
            // Only the columns that are not there: after a downgrade and an upgrade again they still are.
            if (oldVersion < 3) LedgerSql.addUploadColumns(columnsOfCopied(db)).forEach(db::execSQL)
            // Additive: a new table, no row rewritten. A build from before that opens this file leaves the table unused.
            if (oldVersion < 4) db.execSQL(LedgerSql.CREATE_REMOVED)
        }

        private fun columnsOfCopied(db: SQLiteDatabase): Set<String> = db.rawQuery(LedgerSql.COPIED_COLUMNS, null).use { c ->
            val name = c.getColumnIndexOrThrow("name")
            val out = HashSet<String>()
            while (c.moveToNext()) out += c.getString(name)
            out
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private fun db(): SQLiteDatabase = (helper ?: Helper().also { helper = it }).writableDatabase

    /** A database that cannot be opened or written (the phone is full, the disk fails) ends the run: [LedgerFull]. */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: SQLiteException) {
        throw LedgerFull(e)
    }

    /** A little room to write to, before a run starts: the page cache and the log of a database need some. */
    override fun hasRoom(): Boolean = try {
        StatFs((file.parentFile ?: file).path).availableBytes >= MIN_ROOM_BYTES
    } catch (e: Exception) {
        true
    }

    @Synchronized
    override fun records(target: String): Map<String, BackupRecord> = guarded {
        val out = HashMap<String, BackupRecord>()
        db().rawQuery(LedgerSql.SELECT_COPIED, arrayOf(target)).use { c ->
            while (c.moveToNext()) {
                val sha = if (c.isNull(5)) null else c.getString(5)
                val tag = if (c.isNull(6)) null else c.getString(6)
                out[c.getString(0)] = BackupRecord(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4), sha, tag)
            }
        }
        out
    }

    @Synchronized
    override fun skipped(target: String): Map<String, BackupSkip> = guarded {
        val out = HashMap<String, BackupSkip>()
        db().rawQuery("SELECT key, size, modified, reason, at FROM skipped WHERE target = ?", arrayOf(target)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = BackupSkip(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4))
        }
        out
    }

    @Synchronized
    override fun skip(target: String, skip: BackupSkip): Unit = guarded {
        val values = ContentValues().apply {
            put("target", target)
            put("key", skip.key)
            put("size", skip.sizeBytes)
            put("modified", skip.modifiedMs)
            put("reason", skip.reason)
            put("at", skip.atMs)
        }
        db().insertWithOnConflict("skipped", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun lastFinish(target: String): BackupFinish? = guarded {
        db().rawQuery("SELECT json FROM finish WHERE target = ?", arrayOf(target)).use { c ->
            if (c.moveToFirst()) BackupFinishCodec.decode(c.getString(0), target) else null
        }
    }

    @Synchronized
    override fun markFinishShown(target: String, atMs: Long): Unit = guarded {
        lastFinish(target)?.shownIfWrittenAt(atMs)?.let { setFinish(target, it) }
    }

    @Synchronized
    override fun setFinish(target: String, finish: BackupFinish): Unit = guarded {
        val values = ContentValues().apply {
            put("target", target)
            put("json", BackupFinishCodec.encode(finish))
        }
        db().insertWithOnConflict("finish", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun record(target: String, record: BackupRecord): Unit = guarded {
        val values = ContentValues().apply {
            put("target", target)
            put("key", record.key)
            put("size", record.sizeBytes)
            put("modified", record.modifiedMs)
            put("dest", record.destPath)
            put("at", record.atMs)
            // Always written, as NULL when the row has none: a row written again never keeps the hash or tag of the copy before it.
            if (record.sha256 == null) putNull(LedgerSql.SHA) else put(LedgerSql.SHA, record.sha256)
            if (record.copyTag == null) putNull(LedgerSql.TAG) else put(LedgerSql.TAG, record.copyTag)
        }
        val db = db()
        db.insertWithOnConflict("copied", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL(LedgerSql.DELETE_REMOVED_KEY, arrayOf(target, record.key))
        changed()
    }

    @Synchronized
    override fun removed(target: String): Map<String, BackupRemoved> = guarded {
        val out = HashMap<String, BackupRemoved>()
        db().rawQuery(LedgerSql.SELECT_REMOVED, arrayOf(target)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = BackupRemoved(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4), c.getInt(5) != 0)
        }
        out
    }

    /** Both statements or neither: a kill in between never leaves a file in both tables, or in none. */
    private fun moved(insert: String, insertArgs: Array<Any>, delete: String, deleteArgs: Array<Any>, count: String): Int = guarded {
        val db = db()
        var n = 0
        db.beginTransaction()
        try {
            n = db.rawQuery(count, deleteArgs.map { it.toString() }.toTypedArray()).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            db.execSQL(insert, insertArgs)
            db.execSQL(delete, deleteArgs)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (n > 0) changed()
        n
    }

    @Synchronized
    override fun markRemoved(target: String, dest: String, atMs: Long): Int = moved(
        LedgerSql.MOVE_TO_REMOVED, arrayOf<Any>(atMs, target, dest), LedgerSql.DELETE_COPIED_AT, arrayOf<Any>(target, dest),
        "SELECT COUNT(*) FROM copied WHERE target = ? AND dest = ?",
    )

    @Synchronized
    override fun unremove(target: String, dest: String): Int = moved(
        LedgerSql.MOVE_TO_COPIED, arrayOf<Any>(target, dest), LedgerSql.DELETE_REMOVED_AT, arrayOf<Any>(target, dest),
        "SELECT COUNT(*) FROM removed WHERE target = ? AND dest = ?",
    )

    @Synchronized
    override fun recordRemoved(target: String, removed: BackupRemoved): Unit = guarded {
        db().execSQL(
            LedgerSql.UPSERT_REMOVED,
            arrayOf<Any>(target, removed.key, removed.sizeBytes, removed.modifiedMs, removed.destPath, removed.atMs, if (removed.again) 1 else 0),
        )
        changed()
    }

    @Synchronized
    override fun lastRun(target: String): BackupRun? = guarded {
        db().rawQuery("SELECT finished, copied, bytes, failed, complete FROM runs WHERE target = ?", arrayOf(target)).use { c ->
            if (c.moveToFirst()) BackupRun(c.getLong(0), c.getInt(1), c.getLong(2), c.getInt(3), c.getInt(4) != 0) else null
        }
    }

    @Synchronized
    override fun setLastRun(target: String, run: BackupRun): Unit = guarded {
        val values = ContentValues().apply {
            put("target", target)
            put("finished", run.finishedMs)
            put("copied", run.copied)
            put("bytes", run.bytes)
            put("failed", run.failed)
            put("complete", if (run.complete) 1 else 0)
        }
        db().insertWithOnConflict("runs", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun clear(target: String): Unit = guarded {
        val db = db()
        db.delete("copied", "target = ?", arrayOf(target))
        db.delete("runs", "target = ?", arrayOf(target))
        db.delete("skipped", "target = ?", arrayOf(target))
        db.delete("finish", "target = ?", arrayOf(target))
        db.delete("removed", "target = ?", arrayOf(target))
        changed()
    }

    @Synchronized
    override fun forget(target: String, key: String): Unit = guarded {
        db().delete("copied", "target = ? AND key = ?", arrayOf(target, key))
        changed()
    }

    companion object {
        private val _changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

        /**
         * Counts every change of the rows of copied files (a file copied, a row or a destination forgotten), in this process: what shows
         * which files are backed up reads the rows again when it moves (the grid's backup marks, coalesced there). A count only.
         */
        val changes: kotlinx.coroutines.flow.StateFlow<Long> get() = _changes

        private fun changed() {
            _changes.value++
        }

        const val FILE_NAME = "backup-ledger.db"
        private const val SCHEMA = 4

        /** Less than this free on the phone and a run does not start: the ledger could not be written. */
        const val MIN_ROOM_BYTES = 16L * 1024 * 1024
    }
}
