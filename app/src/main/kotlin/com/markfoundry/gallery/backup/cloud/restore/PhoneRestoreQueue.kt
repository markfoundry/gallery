package com.markfoundry.gallery.backup.cloud.restore

import android.content.Context
import androidx.work.WorkManager
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.library.LibraryRows
import com.markfoundry.gallery.backup.cloud.library.RestoreCheck
import com.markfoundry.gallery.backup.cloud.library.RestoreNetwork
import com.markfoundry.gallery.backup.cloud.library.RestoreQueue
import com.markfoundry.gallery.backup.cloud.library.RestoreRefusal
import com.markfoundry.gallery.backup.cloud.library.RestoreState
import com.markfoundry.gallery.backup.cloud.library.RestoreStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * The phone's one restore queue for the screens ([RestoreQueue]): the sheet's check, and the taps, which go to [RestoreScheduler]. Sizes, kinds and
 * the "on this phone" marks come from the cloud library's [rows] (what the screen shows; no segment is opened for them), and [details]
 * (`CloudLibrary.details`) only for an id the rows do not hold (an older copy, from Info). The state is the process's one ([RestoreScheduler.state]).
 */
class PhoneRestoreQueue(
    context: Context,
    private val details: suspend (String) -> CloudEntry?,
    /** The rows the library shows now (null: none yet). */
    private val rows: () -> LibraryRows?,
) : RestoreQueue {
    /** A queue with no rows to count from (the Back up page's card, which only shows the queue): every id is looked up in [details]. */
    constructor(context: Context, details: suspend (String) -> CloudEntry?) : this(context, details, { null })

    private val app = context.applicationContext
    private val phone: () -> PhoneSide = { AndroidRestorePhone(app) }

    /** The ids and sizes of the last check, and whether it allowed a restore: [start] queues only what was checked and allowed. */
    @Volatile private var checked: Pair<List<Pair<String, Long>>, Boolean>? = null

    override val state: StateFlow<RestoreState> = RestoreScheduler.state

    init {
        // The card shows the queue as saved (after a restart of the app too), and a queue nothing will run waits for Continue.
        RestoreScheduler.refreshSoon(app)
    }

    override suspend fun check(ids: List<String>): RestoreCheck {
        val chosen = RestoreFacts.chosen(ids, rows(), details)
        return withContext(Dispatchers.IO) {
            val p = phone()
            val facts = RestoreFacts(
                seesEverything = p.seesEverything(),
                readsOriginals = p.readsOriginals(),
                freeBytes = p.freeBytes(),
                backupActive = BackupScheduler.anyActive(WorkManager.getInstance(app).getWorkInfosByTag(BackupScheduler.TAG).get().map { it.state }),
                restoreQueued = RestoreQueueFile(RestoreScheduler.queueFile(app), null).load()?.let { it.status != RestoreStatus.DONE } == true || RestoreScheduler.active(app),
            )
            RestoreFacts.check(chosen, facts).also { checked = chosen.map { it.id to it.size } to it.allowed }
        }
    }

    override fun networkNow(allowMetered: Boolean): RestoreNetwork? = RestoreGate.networkRefusal(DeviceLink.now(app), allowMetered)

    override fun start(ids: List<String>, allowMetered: Boolean): Boolean {
        val (items, allowed) = checked ?: return false
        if (!allowed || items.map { it.first } != ids.distinct()) return false
        // Nothing waits in the background for a network (owner decision 3): no queue on one this restore may not use now.
        if (networkNow(allowMetered) != null) return false
        checked = null
        RestoreScheduler.begin(app, items, allowMetered, phone)
        return true
    }

    override fun stop() = RestoreScheduler.stop(app)

    override fun continueNow() = RestoreScheduler.continueNow(app)

    override fun retryFailed() = RestoreScheduler.retryFailed(app)

    override fun clear() = RestoreScheduler.clear(app, phone)

    override suspend fun clearNow(): Boolean = withContext(Dispatchers.IO) { RestoreScheduler.clearNow(app, phone) }
}

/** One file chosen for a restore, as the sheet counts it: its size, its kind, and whether the cheap checks know it is on this phone. */
internal data class Chosen(val id: String, val size: Long, val video: Boolean, val onPhone: Boolean)

/** What the sheet's refusals are made of, read from the phone. */
internal data class RestoreFacts(
    val seesEverything: Boolean,
    val readsOriginals: Boolean,
    val freeBytes: Long,
    /** Backup work is running or queued (a waiting retry too): no backup is dropped for a restore (design 4). */
    val backupActive: Boolean,
    /** A queue that has not ended is here, or its work is: its card is where to go on. */
    val restoreQueued: Boolean,
) {
    companion object {
        /**
         * The files of [ids] (each once, in order): from [rows] when they hold the id, else from [details] (an older copy); an id neither knows is
         * left out (and [PhoneRestoreQueue.start] refuses a list that is not the checked one).
         */
        suspend fun chosen(ids: List<String>, rows: LibraryRows?, details: suspend (String) -> CloudEntry?): List<Chosen> = ids.distinct().mapNotNull { id ->
            val r = rows?.indexOf(id) ?: -1
            if (r >= 0) Chosen(id, rows!!.sizeBytes(r), rows.isVideo(r), rows.onPhone(r)) else details(id)?.let { Chosen(it.id, it.size, it.mime.startsWith("video/"), onPhone = false) }
        }

        /**
         * The sheet's facts for [chosen], refusals most urgent first. What the cheap checks know is on this phone is counted in
         * [RestoreCheck.alreadyHere] and left out of the bytes (the run leaves it out too). Room: the other files plus the reserve the run leaves free.
         */
        fun check(chosen: List<Chosen>, f: RestoreFacts): RestoreCheck {
            val bytes = chosen.sumOf { if (it.onPhone) 0L else it.size }
            val refusals = buildList {
                if (!f.seesEverything) add(RestoreRefusal.PARTIAL_ACCESS)
                if (!f.readsOriginals) add(RestoreRefusal.NO_LOCATION_ACCESS)
                if (bytes + RestoreEngine.RESERVE_BYTES > f.freeBytes) add(RestoreRefusal.NO_ROOM)
                if (f.backupActive) add(RestoreRefusal.BACKUP_RUNNING)
                if (f.restoreQueued) add(RestoreRefusal.RESTORE_RUNNING)
            }
            val videos = chosen.count { it.video }
            return RestoreCheck(photos = chosen.size - videos, videos = videos, bytes = bytes, freeBytes = f.freeBytes, alreadyHere = chosen.count { it.onPhone }, refusals = refusals)
        }
    }
}
