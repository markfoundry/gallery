package com.markfoundry.gallery.backup

import android.content.ContentValues
import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.os.StatFs
import com.markfoundry.gallery.domain.BackupHash
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupRun
import com.markfoundry.gallery.domain.BackupSkip
import java.io.File

/**
 * The backup ledger on disk: one SQLite file in the app's no-backup folder (`noBackupFilesDir/backup-ledger.db`). A row
 * per file copied (what it was on this phone and where it went) and one per destination for the last run. It is written
 * one file at a time, as each copy is verified, so a run that dies loses at most the file it was on.
 *
 * A write the phone has no room for ([SQLiteException]) is a [LedgerFull], which ends the run: the engine never sees
 * a database exception.
 *
 * The ledger holds no photos and no copy of any file: names, sizes, times and destination paths, and for a bucket the SHA-256 of
 * each file it read to look for a copy already there (`hashes`, docs/DEDUP.md). Losing it costs only a look at the destination next
 * run, which finds the files already there ([BackupEngine]), and one more read of each file for its hash.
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
            db.execSQL(
                """CREATE TABLE copied (
                    target TEXT NOT NULL, key TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
                    dest TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY (target, key)
                )""",
            )
            db.execSQL(
                """CREATE TABLE runs (
                    target TEXT PRIMARY KEY, finished INTEGER NOT NULL, copied INTEGER NOT NULL, bytes INTEGER NOT NULL,
                    failed INTEGER NOT NULL, complete INTEGER NOT NULL
                )""",
            )
            createSkipped(db)
            createFinish(db)
            createHashes(db)
        }

        private fun createHashes(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS hashes (
                    target TEXT NOT NULL, key TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL,
                    sha TEXT NOT NULL, PRIMARY KEY (target, key)
                )""",
            )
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
            if (oldVersion < 3) createHashes(db)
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
        db().rawQuery("SELECT key, size, modified, dest, at FROM copied WHERE target = ?", arrayOf(target)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = BackupRecord(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4))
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
        }
        db().insertWithOnConflict("copied", null, values, SQLiteDatabase.CONFLICT_REPLACE)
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
    override fun hashes(target: String): Map<String, BackupHash> = guarded {
        val out = HashMap<String, BackupHash>()
        db().rawQuery("SELECT key, size, modified, sha FROM hashes WHERE target = ?", arrayOf(target)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = BackupHash(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3))
        }
        out
    }

    @Synchronized
    override fun hash(target: String, hash: BackupHash): Unit = guarded {
        val values = ContentValues().apply {
            put("target", target)
            put("key", hash.key)
            put("size", hash.sizeBytes)
            put("modified", hash.modifiedMs)
            put("sha", hash.sha256)
        }
        db().insertWithOnConflict("hashes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun clear(target: String): Unit = guarded {
        val db = db()
        db.delete("copied", "target = ?", arrayOf(target))
        db.delete("runs", "target = ?", arrayOf(target))
        db.delete("skipped", "target = ?", arrayOf(target))
        db.delete("finish", "target = ?", arrayOf(target))
        db.delete("hashes", "target = ?", arrayOf(target))
    }

    @Synchronized
    override fun forget(target: String, key: String): Unit = guarded {
        db().delete("copied", "target = ? AND key = ?", arrayOf(target, key))
    }

    companion object {
        const val FILE_NAME = "backup-ledger.db"
        private const val SCHEMA = 3

        /** Less than this free on the phone and a run does not start: the ledger could not be written. */
        const val MIN_ROOM_BYTES = 16L * 1024 * 1024
    }
}
