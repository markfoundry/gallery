@file:OptIn(SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.removal

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.cloud.Asked
import com.markfoundry.sealedbucket.backup.cloud.RemovalMode
import com.markfoundry.sealedbucket.backup.cloud.Removals
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.Tombstone
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * The phone's [CloudDeletes]: **the one place in the app that asks the package's writer for a deletion**, and only for what a confirm sheet handed
 * it. A request is saved in the writer's sealed queue and the worker is asked for ([CloudDeleteScheduler]); nothing is sent from here. The list of
 * deleted items is the one [library] read whole in this visit; a put back and an erase hand back exactly the line that was shown.
 */
class PhoneCloudDeletes(context: Context, private val library: LibraryVisit) : CloudDeletes {
    private val app = context.applicationContext

    override val state: StateFlow<DeletesState> get() = CloudDeleteStatus.state

    init {
        CloudDeleteStatus.refreshSoon(app)
    }

    override fun refresh() = CloudDeleteStatus.refreshSoon(app)

    /** Opens the writer for one question and closes it (its keys are wiped); [DeleteAsked.Refused] or null when it cannot be opened. */
    private suspend fun <T> withWriter(cannot: (DeleteAsked.Refused) -> T, block: (Removals) -> T): T = withContext(Dispatchers.IO) {
        try {
            when (val made = CloudSession.phoneRepository(app).removals(BackupStores.ledgerOnUse(app))) {
                is Repository.RemovalsOpen.Cannot -> cannot(DeleteAsked.Refused(made.why))
                is Repository.RemovalsOpen.Ready -> made.use { block(it.removals) }
            }
        } catch (e: IOException) {
            Log.w(TAG, "the saved requests could not be opened, ${e.javaClass.simpleName}")
            cannot(DeleteAsked.Refused())
        }
    }

    /** Saved only when the writer says it queued the request; a refusal with its reason, and any other answer, is "not now": nothing is assumed done. */
    private fun answered(asked: Asked, count: Int): DeleteAsked = when (asked) {
        is Asked.Queued -> {
            CloudDeleteStatus.refresh(app)
            CloudDeleteScheduler.ask(app)
            DeleteAsked.Saved(count)
        }
        is Asked.Refused -> DeleteAsked.Refused(asked.why)
        else -> DeleteAsked.Refused()
    }

    override suspend fun firstDelete(): Boolean = withContext(Dispatchers.IO) {
        val stamp = CloudSession.phoneRepository(app).stamp() ?: return@withContext false
        CloudStores.state(app, stamp).format() < CloudDeleteGate.FORMAT_WITH_DELETES
    }

    override suspend fun delete(items: List<DeleteItem>): DeleteAsked {
        val chosen = items.distinctBy { it.id }
        if (chosen.isEmpty()) return DeleteAsked.Refused()
        return withWriter({ it }) { writer ->
            // The sizes are noted first: a request saved without them would say less on its card, never more.
            CloudDeleteStatus.notes(app)?.remember(chosen)
            answered(writer.request(chosen.map { it.id }, RemovalMode.Delete(CloudDeleteRules.HOLD_DAYS)), chosen.size)
        }
    }

    override suspend fun held(): HeldList {
        val lines = library.deleted() ?: return HeldList(known = false)
        val target = CloudStores.currentBucket(app) ?: return HeldList(known = false)
        return withWriter({ HeldList(known = false) }) { writer ->
            val ledger = BackupStores.ledgerOnUse(app)
            val phone = HashMap<String, Pair<String, Boolean>>()
            for (row in ledger.removed(target).values) if (row.destPath.startsWith(OBJECTS)) phone[row.destPath.removePrefix(OBJECTS)] = row.key to row.again
            val notes = CloudDeleteStatus.notes(app)
            val keptUnder = notes?.kept().orEmpty()
            val known = CloudDeleteRules.Known(
                erased = notes?.erased().orEmpty(),
                kept = lines.values.filter { keptUnder[it.id] == (it.atMs to it.purgeAfterMs) }.mapTo(HashSet()) { it.id },
                phoneKeys = phone,
                asked = writer.pending().flatMapTo(HashSet()) { row -> row.items.map { it.id } },
                sizes = notes?.sizes().orEmpty(),
            )
            val shown = CloudDeleteRules.held(lines.values.map { CloudDeleteRules.Line(it.id, it.atMs, it.purgeAfterMs) }, known, System.currentTimeMillis())
            HeldList(known = true, items = shown, cannotErase = notes?.cannotErase() == true)
        }
    }

    override suspend fun putBack(items: List<HeldItem>): DeleteAsked {
        val chosen = items.filter { it.canPutBack }.distinctBy { it.id }
        if (chosen.isEmpty()) return DeleteAsked.Refused()
        return withWriter({ it }) { writer -> answered(writer.request(chosen.map { it.id }, RemovalMode.PutBack, seenOf(chosen)), chosen.size) }
    }

    override suspend fun eraseNow(items: List<HeldItem>): DeleteAsked {
        val chosen = items.filter { it.canEraseNow }.distinctBy { it.id }
        if (chosen.isEmpty()) return DeleteAsked.Refused()
        return withWriter({ it }) { writer -> answered(writer.request(chosen.map { it.id }, RemovalMode.EraseNow, seenOf(chosen)), chosen.size) }
    }

    override suspend fun backUpAgain(item: HeldItem): Boolean {
        val key = item.phoneKey?.takeIf { item.canBackUpAgain } ?: return false
        return withWriter({ false }) { writer -> writer.backUpAgain(key) }
    }

    override suspend fun cancel(): Int = withWriter({ 0 }) { writer ->
        writer.pending().toList().sumOf { writer.cancel(it.rowId) }.also { CloudDeleteStatus.refresh(app) }
    }

    override fun dismissResult() {
        Thread({
            CloudDeleteStatus.notes(app)?.dismissResult()
            CloudDeleteStatus.refresh(app)
        }, "cloud-delete-dismiss").apply { isDaemon = true }.start()
    }

    private companion object {
        const val TAG = "CloudDelete"
        const val OBJECTS = "o/"
    }
}

/**
 * The line of the cloud's list each item was shown with, handed back with a put back or an erase: exactly the times the list showed, so the writer
 * does nothing for an id whose line has changed since (deleted again, put back or erased on another device).
 */
internal fun seenOf(items: List<HeldItem>): Map<String, Tombstone> = items.associate { it.id to Tombstone(it.id, it.atMs, it.purgeAfterMs) }
