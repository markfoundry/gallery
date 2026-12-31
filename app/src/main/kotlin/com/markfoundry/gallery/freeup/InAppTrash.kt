package com.markfoundry.gallery.freeup

import android.content.Context
import com.markfoundry.gallery.log.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONObject

/**
 * When this app last sent a Trash request that is not Free up space's own (the Vault, JPG to HEIC, the library's Move to Trash, an
 * undo's copies; a permanent delete is no Trash request and keeps none), kept in `no_backup/freeup/` across restarts: one time, no ids,
 * no names. A photo Free up space asked for and finds in Trash after its request is never taken as that request's Allow once another
 * one went out since ([FreeUpRules.noOtherTrashSince]): after a Deny, the Vault trashes the very bytes that were checked. The time kept
 * only goes forward (the later of the clock and the kept one), so a clock set ahead and back again before another Trash request keeps
 * that later time: nothing asked before the clock catches up with it is taken as a late Allow (it is still read, and said when it
 * changed). Anything unsure keeps now: a damaged file, or a write that never finished (its temporary file left), is written again
 * with now at the next look; a write that fails takes the old file away, so the next look, in this process or after a restart,
 * keeps now too instead of an older time.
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
        val at = maxOf(nowMs, latest, read(dir, nowMs)?.takeIf { it != Long.MAX_VALUE } ?: 0L)
        latest = at
        return write(dir, at)
    }

    @Synchronized
    internal fun lastAt(dir: File, nowMs: Long): Long {
        read(dir, nowMs)?.let { return maxOf(it, latest) }
        val at = maxOf(nowMs, latest)
        if (!write(dir, at)) return Long.MAX_VALUE
        latest = at
        return at
    }

    /**
     * The kept time; null when none was ever kept. A damaged file or a write that never finished (its temporary file is still there)
     * is not known, so it is written again as the later of now and what can still be read ([heal]): [Long.MAX_VALUE] when that fails.
     */
    private fun read(dir: File, nowMs: Long): Long? {
        val file = File(dir, FILE)
        val tmp = File(dir, "$FILE.tmp")
        if (tmp.exists()) return heal(dir, nowMs, maxOf(timeIn(tmp) ?: 0L, timeIn(file) ?: 0L))
        if (!file.exists()) return null
        return timeIn(file) ?: heal(dir, nowMs, 0L)
    }

    private fun heal(dir: File, nowMs: Long, readable: Long): Long {
        val at = maxOf(nowMs, latest, readable)
        if (!write(dir, at)) return Long.MAX_VALUE
        Log.w(TAG, "heal: the kept time was not whole, now kept")
        return at
    }

    private fun timeIn(file: File): Long? = try {
        JSONObject(file.readText()).getLong("at")
    } catch (e: Exception) {
        null
    }

    /** Whole or not at all: a failure takes the old file away (best effort), so no older time is read after it. */
    private fun write(dir: File, at: Long): Boolean {
        val file = File(dir, FILE)
        val tmp = File(dir, "$FILE.tmp")
        val done = try {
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
        if (!done && file.exists() && !file.delete()) Log.w(TAG, "write: failed, and the older time could not be taken away")
        return done
    }

    /** Tests only: forgets this process's time. */
    internal fun forget() {
        latest = 0L
    }
}
