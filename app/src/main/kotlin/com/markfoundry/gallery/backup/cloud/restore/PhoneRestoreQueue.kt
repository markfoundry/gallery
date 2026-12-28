package com.markfoundry.gallery.backup.cloud.restore

import android.content.Context
import androidx.work.WorkManager
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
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
 * The phone's one restore queue for the screens ([RestoreQueue]): the sheet's check, and the taps, which go to [RestoreScheduler]. [details] is the
 * cloud library's list (`CloudLibrary.details`): the only place sizes and kinds come from. The state is the process's one ([RestoreScheduler.state]).
 */
class PhoneRestoreQueue(context: Context, private val details: suspend (String) -> CloudEntry?) : RestoreQueue {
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
        val entries = ids.distinct().mapNotNull { details(it) }
        return withContext(Dispatchers.IO) {
            val p = phone()
            val facts = RestoreFacts(
                seesEverything = p.seesEverything(),
                readsOriginals = p.readsOriginals(),
                freeBytes = p.freeBytes(),
                backupActive = BackupScheduler.anyActive(WorkManager.getInstance(app).getWorkInfosByTag(BackupScheduler.TAG).get().map { it.state }),
                restoreQueued = RestoreQueueFile(RestoreScheduler.queueFile(app), null).load()?.let { it.status != RestoreStatus.DONE } == true || RestoreScheduler.active(app),
            )
            RestoreFacts.check(entries, facts).also { checked = entries.map { it.id to it.size } to it.allowed }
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
}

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
        /** The sheet's facts for [entries], refusals most urgent first. Room: every file plus the reserve the run leaves free. */
        fun check(entries: List<CloudEntry>, f: RestoreFacts): RestoreCheck {
            val bytes = entries.sumOf { it.size }
            val refusals = buildList {
                if (!f.seesEverything) add(RestoreRefusal.PARTIAL_ACCESS)
                if (!f.readsOriginals) add(RestoreRefusal.NO_LOCATION_ACCESS)
                if (bytes + RestoreEngine.RESERVE_BYTES > f.freeBytes) add(RestoreRefusal.NO_ROOM)
                if (f.backupActive) add(RestoreRefusal.BACKUP_RUNNING)
                if (f.restoreQueued) add(RestoreRefusal.RESTORE_RUNNING)
            }
            val videos = entries.count { it.mime.startsWith("video/") }
            return RestoreCheck(photos = entries.size - videos, videos = videos, bytes = bytes, freeBytes = f.freeBytes, refusals = refusals)
        }
    }
}
