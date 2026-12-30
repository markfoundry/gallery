package com.markfoundry.gallery.backup

import android.content.Context
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import java.io.File
import java.util.concurrent.Executor

/** The ledger id of the destination in [config], or null when there is none. The app's settings, so it lives beside them, not in the cloud package. */
fun BackupTargetIds.of(config: BackupConfig): String? = config.cloudTarget ?: config.treeUri?.let(::saf)

/** The backup's two stores, one of each per process: `backup.json` (the choices) and the SQLite ledger. */
object BackupStores {
    @Volatile private var config: JsonFileState<BackupConfig>? = null
    @Volatile private var ledger: BackupLedger? = null

    fun config(context: Context): JsonFileState<BackupConfig> = config ?: synchronized(this) {
        config ?: configAt(File(context.applicationContext.filesDir, "backup.json")).also { config = it }
    }

    internal fun configAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<BackupConfig> =
        JsonFileState.ofObject(file, BackupConfig::fromJsonObject, BackupConfig::toJson, "version", BackupConfig.VERSION, writer)

    fun ledger(context: Context): BackupLedger = ledger ?: synchronized(this) {
        ledger ?: SqliteBackupLedger(context.applicationContext).also { ledger = it }
    }

    /** [ledger], asked for at its first question and not now: for what may be made on the main thread (a screen's visit of the cloud library, the restore job). */
    fun ledgerOnUse(context: Context): BackupLedger {
        val app = context.applicationContext
        return LedgerOnUse { ledger(app) }
    }
}
