package com.markfoundry.gallery.backup.cloud.removal

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.log.Log
import java.io.IOException

/**
 * What this phone remembers of its deletes, **read only**, for the words that must not promise more than is true: the confirm sheet and the card
 * (a key that can only hide), and the "Stop using this cloud" confirm (requests not sent yet, requests a run has started on, items deleted and maybe not erased yet). It reads
 * the notes, the saved requests through the package's read-only view and the backup's list; it writes nothing and can cause no delete.
 */
object CloudDeleteFacts {
    /**
     * [read], or null when it cannot be read now. A reading that throws anything (a file that cannot be opened, a full ledger, a damaged note)
     * is "not known": the words that depend on it then say so, and no screen falls over a fact it only wanted to mention.
     */
    internal inline fun <T> readOrNull(what: String, read: () -> T?): T? = try {
        read()
    } catch (e: IOException) {
        Log.w(TAG, "$what: could not be read, ${e.javaClass.simpleName}")
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "$what: could not be read, ${e.javaClass.simpleName}")
        null
    }

    /** An earlier run found that the key in use cannot erase files: what is "erased" with it is hidden and still stored. Blocking. */
    fun cannotErase(context: Context): Boolean = readOrNull("cannotErase") { CloudDeleteStatus.notes(context.applicationContext)?.cannotErase() } == true

    /**
     * What stopping would leave behind in the cloud in use. [unsent]: items of requests saved on this phone that no run has started on (they
     * are dropped with the cloud's records on this phone, and nothing of them is done). [begun]: items of requests a run has started on and not
     * settled: the cloud may hold the change already, and stopping does not take it back. [held]: items this phone deleted there that it does
     * not know to be erased (the copies its backup list holds as deleted, and the ids its notes keep and no run reported gone).
     */
    data class Left(val unsent: Int = 0, val held: Int = 0, val begun: Int = 0) {
        val nothing: Boolean get() = unsent == 0 && held == 0 && begun == 0
    }

    /** [Left] from what was read: [waiting], every id a saved request names, of which [begun] are the ones a run has started on. Pure. */
    fun left(waiting: Set<String>, removed: Collection<String>, noted: Set<String>, erased: Set<String>, begun: Set<String> = emptySet()): Left {
        val started = begun intersect waiting
        return Left(unsent = waiting.size - started.size, held = ((removed + noted).toSet() - erased - waiting).size, begun = started.size)
    }

    /** [Left] for the cloud in use now, or null when it cannot be read (the confirm then says it does not know). Blocking. */
    fun left(context: Context): Left? {
        val app = context.applicationContext
        return readOrNull("left") {
            val repository = CloudSession.phoneRepository(app)
            val waiting = repository.waiting() ?: return null
            val notes = CloudDeleteStatus.notes(app, repository) ?: return null
            val target = BackupStores.config(app).flow.value.cloudTarget
            val removed = if (target == null) emptyList() else BackupStores.ledgerOnUse(app).removed(target).values.map { it.destPath.substringAfterLast('/') }
            left(waiting.leaving + waiting.comingBack, removed, notes.sizes().keys, notes.erased(), waiting.begun)
        }
    }

    private const val TAG = "CloudDelete"
}
