package com.markfoundry.gallery.backup.cloud.removal

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.LedgerFull
import java.io.IOException

/**
 * What this phone remembers of its deletes, **read only**, for the words that must not promise more than is true: the confirm sheet and the card
 * (a key that can only hide), and the "Stop using this cloud" confirm (requests not sent yet, items deleted and maybe not erased yet). It reads
 * the notes, the saved requests through the package's read-only view and the backup's list; it writes nothing and can cause no delete.
 */
object CloudDeleteFacts {
    /** An earlier run found that the key in use cannot erase files: what is "erased" with it is hidden and still stored. Blocking. */
    fun cannotErase(context: Context): Boolean = try {
        CloudDeleteStatus.notes(context.applicationContext)?.cannotErase() == true
    } catch (e: IOException) {
        Log.w(TAG, "cannotErase: the notes could not be read, ${e.javaClass.simpleName}")
        false
    }

    /**
     * What stopping would leave behind in the cloud in use. [unsent]: items of requests saved on this phone that no run has sent or settled (they
     * are dropped with the cloud's records on this phone). [held]: items this phone deleted there that it does not know to be erased (the copies
     * its backup list holds as deleted, and the ids its notes keep and no run reported gone).
     */
    data class Left(val unsent: Int = 0, val held: Int = 0) {
        val nothing: Boolean get() = unsent == 0 && held == 0
    }

    /** [Left] from what was read. Pure. */
    fun left(unsent: Set<String>, removed: Collection<String>, noted: Set<String>, erased: Set<String>): Left =
        Left(unsent = unsent.size, held = ((removed + noted).toSet() - erased - unsent).size)

    /** [Left] for the cloud in use now, or null when it cannot be read (the confirm then says it does not know). Blocking. */
    fun left(context: Context): Left? {
        val app = context.applicationContext
        return try {
            val repository = CloudSession.phoneRepository(app)
            val waiting = repository.waiting() ?: return null
            val notes = CloudDeleteStatus.notes(app, repository) ?: return null
            val target = BackupStores.config(app).flow.value.cloudTarget
            val removed = if (target == null) emptyList() else BackupStores.ledgerOnUse(app).removed(target).values.map { it.destPath.substringAfterLast('/') }
            left(waiting.leaving + waiting.comingBack, removed, notes.sizes().keys, notes.erased())
        } catch (e: IOException) {
            Log.w(TAG, "left: could not be read, ${e.javaClass.simpleName}")
            null
        } catch (e: LedgerFull) {
            Log.w(TAG, "left: could not be read, ${e.javaClass.simpleName}")
            null
        }
    }

    private const val TAG = "CloudDelete"
}
