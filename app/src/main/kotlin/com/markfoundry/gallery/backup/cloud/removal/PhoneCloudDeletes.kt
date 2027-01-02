@file:OptIn(SealedBucketInternal::class)

package com.markfoundry.gallery.backup.cloud.removal

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.cloud.Asked
import com.markfoundry.sealedbucket.backup.cloud.RemovalAction
import com.markfoundry.sealedbucket.backup.cloud.RemovalMode
import com.markfoundry.sealedbucket.backup.cloud.Removals
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.Tombstone
import com.markfoundry.sealedbucket.backup.cloud.engine.seenFormat
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * What a confirm sheet or the card asks of the package's writer, over nothing of Android: the writer is opened for one question and closed (its
 * keys are wiped), behind [gate], so nothing is saved for a destination that is being forgotten. [notes]: the sizes of what this phone
 * deleted; [saved]: a request was queued (the card reads it, and the worker is asked for). Nothing here reaches the cloud.
 */
internal class DeleteRequests(
    private val open: () -> Repository.RemovalsOpen,
    private val notes: () -> DeleteNotes?,
    private val gate: DeleteRunGate,
    private val saved: () -> Unit,
) {
    /** Opens the writer for one question; [cannot] when it cannot be opened now (with the destination's reason, when it gave one). */
    fun <T> withWriter(cannot: (DeleteAsked.Refused) -> T, block: (Removals) -> T): T = gate.within({ cannot(DeleteAsked.Refused()) }) {
        try {
            when (val made = open()) {
                is Repository.RemovalsOpen.Cannot -> cannot(DeleteAsked.Refused(made.why))
                is Repository.RemovalsOpen.Ready -> made.use { block(it.removals) }
            }
        } catch (e: IOException) {
            Log.w(TAG, "the saved requests could not be opened, ${e.javaClass.simpleName}")
            cannot(DeleteAsked.Refused())
        }
    }

    /**
     * Saved only when the writer says it queued the request; a refusal keeps its reason (the destination's, or that some of the items already
     * wait), and any other answer is "not now": nothing is assumed done.
     */
    private fun answered(asked: Asked, count: Int): DeleteAsked = when (asked) {
        is Asked.Queued -> {
            saved()
            DeleteAsked.Saved(count)
        }
        is Asked.Refused -> DeleteAsked.Refused(asked.why, asked.alreadyAsked.size)
        else -> DeleteAsked.Refused()
    }

    fun saveDelete(items: List<DeleteItem>): DeleteAsked {
        val chosen = items.distinctBy { it.id }
        if (chosen.isEmpty()) return DeleteAsked.Refused()
        return withWriter({ it }) { writer ->
            // The sizes are noted first: a request saved without them would say less on its card, never more.
            notes()?.remember(chosen)
            answered(writer.request(chosen.map { it.id }, RemovalMode.Delete(CloudDeleteRules.HOLD_DAYS)), chosen.size)
        }
    }

    fun savePutBack(items: List<HeldItem>): DeleteAsked {
        val chosen = items.filter { it.canPutBack }.distinctBy { it.id }
        if (chosen.isEmpty()) return DeleteAsked.Refused()
        return withWriter({ it }) { writer -> answered(writer.request(chosen.map { it.id }, RemovalMode.PutBack, seenOf(chosen)), chosen.size) }
    }

    fun saveErase(items: List<HeldItem>): DeleteAsked {
        val chosen = items.filter { it.canEraseNow }.distinctBy { it.id }
        if (chosen.isEmpty()) return DeleteAsked.Refused()
        return withWriter({ it }) { writer -> answered(writer.request(chosen.map { it.id }, RemovalMode.EraseNow, seenOf(chosen)), chosen.size) }
    }

    /**
     * The card's Cancel: every delete and erase no run has started on leaves the queue. **A put back that waits is never taken out here**: it
     * was asked for while its item could still be put back, and dropped it would let the item be erased when its hold ends. What a run has
     * started on stays and is counted, so the card can say that no cancel takes it back. Null: the requests could not be opened.
     */
    fun cancel(): DeleteCancelled? = withWriter({ null }) { writer ->
        var cancelled = 0
        var deletes = 0
        var erases = 0
        for (row in writer.pending()) {
            if (row.action == RemovalAction.PUT_BACK) continue
            val took = writer.cancel(row.rowId)
            cancelled += took
            if (row.action == RemovalAction.ERASE_NOW) erases += row.items.size - took else deletes += row.items.size - took
        }
        DeleteCancelled(cancelled, deletes, erases)
    }

    private companion object {
        const val TAG = "CloudDelete"
    }
}

/**
 * The phone's [CloudDeletes]: **the one place in the app that asks the package's writer for a deletion**, and only for what a confirm sheet handed
 * it. A request is saved in the writer's sealed queue ([DeleteRequests]) and the worker is asked for ([CloudDeleteScheduler]); nothing is sent
 * from here. The list of deleted items is the one [library] read whole in this visit; a put back and an erase hand back exactly the line that was shown.
 */
class PhoneCloudDeletes(context: Context, private val library: LibraryVisit) : CloudDeletes {
    private val app = context.applicationContext
    private val requests = DeleteRequests(
        open = { CloudSession.phoneRepository(app).removals(BackupStores.ledgerOnUse(app)) },
        notes = { CloudDeleteStatus.notes(app) },
        gate = CloudDeleteScheduler.gate,
        saved = {
            CloudDeleteStatus.refresh(app)
            CloudDeleteScheduler.ask(app)
        },
    )

    override val state: StateFlow<DeletesState> get() = CloudDeleteStatus.state

    init {
        CloudDeleteStatus.refreshSoon(app)
    }

    override fun refresh() = CloudDeleteStatus.refreshSoon(app)

    override suspend fun firstDelete(): Boolean = withContext(Dispatchers.IO) {
        // Not known is not 0, so it is not called the first.
        CloudSession.phoneRepository(app).seenFormat()?.let { it < CloudDeleteGate.FORMAT_WITH_DELETES } ?: false
    }

    override suspend fun delete(items: List<DeleteItem>): DeleteAsked = withContext(Dispatchers.IO) { requests.saveDelete(foldered(items, { library.details(it)?.folder })) }

    override suspend fun held(): HeldList {
        val lines = library.deleted() ?: return HeldList(known = false)
        val target = CloudStores.currentBucket(app) ?: return HeldList(known = false)
        return withContext(Dispatchers.IO) {
            requests.withWriter({ HeldList(known = false) }) { writer ->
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
                HeldList(known = true, items = noted(shown, notes?.looks().orEmpty()), cannotErase = notes?.cannotErase() == true)
            }
        }
    }

    override suspend fun putBack(items: List<HeldItem>): DeleteAsked = withContext(Dispatchers.IO) { requests.savePutBack(items) }

    override suspend fun eraseNow(items: List<HeldItem>): DeleteAsked = withContext(Dispatchers.IO) { requests.saveErase(items) }

    override suspend fun backUpAgain(item: HeldItem): Boolean {
        val key = item.phoneKey?.takeIf { item.canBackUpAgain } ?: return false
        return withContext(Dispatchers.IO) { requests.withWriter({ false }) { writer -> writer.backUpAgain(key) } }
    }

    override suspend fun cancel(): DeleteCancelled? = withContext(Dispatchers.IO) { requests.cancel().also { CloudDeleteStatus.refresh(app) } }

    override fun dismissResult() {
        Thread({
            CloudDeleteStatus.notes(app)?.dismissResult()
            CloudDeleteStatus.refresh(app)
        }, "cloud-delete-dismiss").apply { isDaemon = true }.start()
    }

    private companion object {
        const val OBJECTS = "o/"
    }
}

/**
 * [items], each not private one with its folder's mark ([folderOf], which only the list names and only until the delete is applied). Best effort:
 * once [budgetMs] is spent, or where the folder cannot be read, an item goes without; the delete is never held back or lost for a mark.
 */
internal suspend fun foldered(
    items: List<DeleteItem>,
    folderOf: suspend (id: String) -> String?,
    budgetMs: Long = FOLDER_BUDGET_MS,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
): List<DeleteItem> {
    val until = nowMs() + budgetMs
    return items.map { item ->
        if (item.isPrivate != false || nowMs() >= until) return@map item
        val folder = try {
            folderOf(item.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CloudDelete", "foldered: a folder could not be read, ${e.javaClass.simpleName}")
            null
        }
        item.copy(folderPrint = folder?.let(::folderPrint))
    }
}

private const val FOLDER_BUDGET_MS = 1_500L

/** The ids of deleted items that had a file on this phone: the list still shows them after an erase, so their notes are kept. */
internal fun filedDeletes(ledger: BackupLedger, target: String): Set<String> = ledger.removed(target).values.mapTo(HashSet()) { it.destPath.removePrefix("o/") }

/** [items] with what this phone noted of each when it deleted it ([DeleteNotes.looks]); an item it noted nothing of is not known. */
internal fun noted(items: List<HeldItem>, looks: Map<String, DeleteLook>): List<HeldItem> =
    items.map { item -> looks[item.id]?.let { item.copy(dateTakenMs = it.takenMs, isPrivate = it.isPrivate, folderPrint = it.folderPrint) } ?: item }

/**
 * The line of the cloud's list each item was shown with, handed back with a put back or an erase: exactly the times the list showed, so the writer
 * does nothing for an id whose line has changed since (deleted again, put back or erased on another device).
 */
internal fun seenOf(items: List<HeldItem>): Map<String, Tombstone> = items.associate { it.id to Tombstone(it.id, it.atMs, it.purgeAfterMs) }
