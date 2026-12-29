package com.markfoundry.gallery.ui.settings

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.log.LogFile
import com.markfoundry.gallery.ui.viewer.cutout.CutoutExport
import java.io.File

/**
 * "Share log": the log file is in a folder the app's file provider does not expose, so a copy of both files (oldest line first) is made in the
 * cache's `share` folder, the one folder it does expose, as `log-<time>/gallery-log.txt`. Each new copy removes any over a day old, as the
 * photo shares do ([CutoutExport.cleanOldShares]); the name does not start with a photo's id, so the Vault's clean-up leaves it alone.
 */
internal object LogShare {
    private const val TAG = "LogShare"
    private const val SHARE_DIR = "share"
    private const val NAME = "gallery-log.txt"

    /** The copy to share, or null when there is nothing to share (no line yet) or it could not be made. Blocking: off the main thread. */
    fun prepare(context: Context, nowMs: Long = System.currentTimeMillis()): File? =
        prepare(File(context.cacheDir, SHARE_DIR), nowMs, LogFile::exportTo)

    internal fun prepare(shareDir: File, nowMs: Long, export: (File) -> Boolean): File? {
        CutoutExport.cleanOldShares(shareDir, nowMs)
        val folder = File(shareDir, "log-$nowMs")
        val file = File(folder, NAME)
        val made = export(file) && file.length() > 0
        if (!made) folder.deleteRecursively()
        return file.takeIf { made }
    }

    /** The system share sheet with [file] as plain text. False when no sheet could open. */
    fun share(context: Context, file: File): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching { context.startActivity(Intent.createChooser(send, null)) }
            .onFailure { Log.w(TAG, "share: no share sheet", it) }
            .isSuccess
    }
}
