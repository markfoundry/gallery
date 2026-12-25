package com.markfoundry.gallery.backup

import android.content.ContentValues
import android.content.Context
import android.database.DefaultDatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupRun
import java.io.File

/**
 * The backup ledger on disk: one SQLite file in the app's no-backup folder (`noBackupFilesDir/backup-ledger.db`). A row
 * per file copied (what it was on this phone and where it went) and one per destination for the last run. It is written
 * one file at a time, as each copy is verified, so a run that dies loses at most the file it was on.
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
        }

        // Version 1 so far; a later change adds a migration here and never drops what was copied.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private fun db(): SQLiteDatabase = (helper ?: Helper().also { helper = it }).writableDatabase

    @Synchronized
    override fun records(target: String): Map<String, BackupRecord> {
        val out = HashMap<String, BackupRecord>()
        db().rawQuery("SELECT key, size, modified, dest, at FROM copied WHERE target = ?", arrayOf(target)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = BackupRecord(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4))
        }
        return out
    }

    @Synchronized
    override fun record(target: String, record: BackupRecord) {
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
    override fun lastRun(target: String): BackupRun? =
        db().rawQuery("SELECT finished, copied, bytes, failed, complete FROM runs WHERE target = ?", arrayOf(target)).use { c ->
            if (c.moveToFirst()) BackupRun(c.getLong(0), c.getInt(1), c.getLong(2), c.getInt(3), c.getInt(4) != 0) else null
        }

    @Synchronized
    override fun setLastRun(target: String, run: BackupRun) {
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
    override fun clear(target: String) {
        val db = db()
        db.delete("copied", "target = ?", arrayOf(target))
        db.delete("runs", "target = ?", arrayOf(target))
    }

    companion object {
        const val FILE_NAME = "backup-ledger.db"
        private const val SCHEMA = 1
    }
}
