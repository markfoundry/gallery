package com.markfoundry.gallery.freeup

import android.content.Context
import com.markfoundry.gallery.log.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONObject

/**
 * When this app last sent a Trash request that is not Free up space's own (the Vault, JPG to HEIC, a delete, an undo's copies), kept
 * in `no_backup/freeup/` across restarts: one time, no ids, no names. A photo Free up space asked for and finds in Trash long after its
 * request is never taken as that request's late Allow once another one went out since ([FreeUpRules.mayBeLateAllow]): after a Deny,
 * the Vault trashes the very bytes that were checked. The time kept only goes forward (the later of the clock and the kept one).
 */
object InAppTrash {
    private const val TAG = "InAppTrash"
    const val FILE = "trash-requests.json"

    /** The latest [sent] of this process, also when its write failed: a reader here never sees an older time. */
    @Volatile private var latest = 0L

    private fun dirOf(context: Context) = File(context.applicationContext.noBackupFilesDir, FreeUpStore.DIR)

    /** Kept before the request's writes or dialog. Blocking (a small fsynced write): off the main thread. */
    fun sent(context: Context) {
        if (!sent(dirOf(context), System.currentTimeMillis())) Log.w(TAG, "sent: the time could not be kept")
    }

    /**
     * When the last one went out. With no time kept yet (a new install, or an update from a build that kept none, whose Vault may
     * have trashed something an hour ago) the first look keeps now and gives it: nothing asked before this build ran is ever taken
     * as a late Allow. [Long.MAX_VALUE] when the time cannot be read or kept (then nothing is).
     */
    fun lastAt(context: Context): Long = lastAt(dirOf(context), System.currentTimeMillis())

    /** False when the write failed (this process still knows the time). */
    @Synchronized
    internal fun sent(dir: File, nowMs: Long): Boolean {
        val at = maxOf(nowMs, latest, read(dir)?.takeIf { it != Long.MAX_VALUE } ?: 0L)
        latest = at
        return write(dir, at)
    }

    @Synchronized
    internal fun lastAt(dir: File, nowMs: Long): Long {
        read(dir)?.let { return maxOf(it, latest) }
        val at = maxOf(nowMs, latest)
        if (!write(dir, at)) return Long.MAX_VALUE
        latest = at
        return at
    }

    /** The kept time; null when none was ever kept; [Long.MAX_VALUE] for a damaged file or a write that never finished (its temporary file is still there). */
    private fun read(dir: File): Long? {
        val file = File(dir, FILE)
        if (File(dir, "$FILE.tmp").exists()) return Long.MAX_VALUE
        if (!file.exists()) return null
        return try {
            JSONObject(file.readText()).getLong("at")
        } catch (e: Exception) {
            Long.MAX_VALUE
        }
    }

    private fun write(dir: File, at: Long): Boolean {
        val file = File(dir, FILE)
        val tmp = File(dir, "$FILE.tmp")
        return try {
            dir.mkdirs()
            FileOutputStream(tmp).use { out ->
                out.write(JSONObject().put("at", at).toString().toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            tmp.renameTo(file)
        } catch (e: IOException) {
            false
        }
    }

    /** Tests only: forgets this process's time. */
    internal fun forget() {
        latest = 0L
    }
}
