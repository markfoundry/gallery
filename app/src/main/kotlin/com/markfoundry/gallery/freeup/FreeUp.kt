package com.markfoundry.gallery.freeup

import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.ProcessDialogs
import com.markfoundry.gallery.backup.BackupRunning
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.LedgerFull
import com.markfoundry.gallery.backup.TargetUnavailable
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.vault.VaultInbox
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** The process's Free up space for the screens: `FreeUp.engine(context)`. */
object FreeUp {
    @Volatile private var service: FreeUpService? = null

    fun engine(context: Context): FreeUpEngine = service(context)

    internal fun service(context: Context): FreeUpService = service ?: synchronized(this) {
        service ?: FreeUpService(context.applicationContext).also { service = it }
    }
}

/**
 * The screen's [MediaActions] as Free up space asks it: Trash and Restore requests, and how many dialogs were answered, counted for
 * the whole process (a move that outlives a recreated screen still sees the answer the new screen got).
 */
fun MediaActions.freeUpRequests(): TrashRequests {
    val actions = this
    return object : TrashRequests {
        override val answered: Int get() = ProcessDialogs.ANSWERED.get()
        override val unasked: Int get() = ProcessDialogs.UNASKED.get()

        override fun trash(items: List<MediaItem>) = actions.trash(items)

        override fun restore(items: List<MediaItem>) = actions.restore(items)
    }
}

/**
 * [FreeUpEngine] on the phone: the backup's settings and ledger, the library, the free-up store in `no_backup/freeup/`, the check
 * worker and the mover. Everything runs on [Dispatchers.IO].
 */
internal class FreeUpService(private val app: Context) : FreeUpEngine {
    val store = FreeUpStore(File(app.noBackupFilesDir, FreeUpStore.DIR))
    val local = LocalOriginals(app)

    /**
     * When this process first used Free up space (at the shell's start), on the elapsed clock: a move whose answer was not seen waits
     * two minutes from the later of it and its own request ([sent]), however the wall clock is set.
     */
    private val startedElapsed = SystemClock.elapsedRealtime()
    private val sent = SentTimes()
    private val recovery = FreeUpRecovery(store, local, FreeUpRunning.global, startedElapsed, elapsed = SystemClock::elapsedRealtime, sent = sent)

    private val now: Long get() = System.currentTimeMillis()

    fun destination(): Pair<FreeUpDestination?, FreeUpRefusal?> = FreeUpRules.destinationOf(BackupStores.config(app).flow.value)

    /** The storage volumes Android lists now (cards and USB drives included, mounted or not). Empty when it does not answer. */
    fun volumes(): List<StorageVolumeInfo> = try {
        app.getSystemService(StorageManager::class.java)?.storageVolumes.orEmpty().map {
            StorageVolumeInfo(it.uuid, it.isPrimary, it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY)
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "volumes: the storage list could not be read, ${e.javaClass.simpleName}")
        emptyList()
    }

    /** A backup is inside its work, or its worker runs. */
    fun backupRunning(): Boolean = !BackupRunning.global.awaitIdle(0) || FreeUpScheduler.backupWorkRunning(app)

    /**
     * [refusal], blocking. The destination's volume must be mounted now and not the phone's own ([FreeUpRules.volumeRefusal]); with
     * [askDrive] the drive's root is also asked once whether it answers; it is never listed.
     */
    fun refusalNow(askDrive: Boolean = true): FreeUpRefusal? {
        val (dest, why) = destination()
        if (why != null || dest == null) return why ?: FreeUpRefusal.NO_DESTINATION
        val volume = FreeUpRules.volumeRefusal(dest, volumes())
        if (volume == FreeUpRefusal.NOT_CONNECTED) noteAway(dest)
        if (volume == FreeUpRefusal.ON_THIS_PHONE) return volume
        if (MediaAccess.current(app) == Access.NONE) return FreeUpRefusal.NO_PHOTO_ACCESS
        if (!local.canReadOriginals) return FreeUpRefusal.LOCATION_ACCESS_OFF
        if (!SafGrants.canWrite(app, dest.treeUri)) return FreeUpRefusal.NO_GRANT
        // Photos offered to the Vault are in the library in the clear until the import ends: nothing is freed meanwhile.
        if (VaultImportHold.isOpen(app) || VaultInbox.shared.count.value > 0) return FreeUpRefusal.VAULT_IMPORT_OPEN
        if (backupRunning()) return FreeUpRefusal.BACKUP_RUNNING
        if (volume != null) return volume
        if (askDrive && !DriveSource.isReachable(app, dest.treeUri)) return FreeUpRefusal.NOT_CONNECTED
        return null
    }

    /** The drive is not mounted now: a copy written before this can no longer be read back from the phone's memory. */
    private fun noteAway(dest: FreeUpDestination) {
        try {
            store.markAway(dest.volumeId, now)
        } catch (e: RuntimeException) {
            Log.w(TAG, "noteAway: not kept, ${e.javaClass.simpleName}")
        }
    }

    /** The destination as `backup.json` and the mounted volumes say now (the mover asks before every batch). */
    fun current(): Pair<FreeUpDestination?, FreeUpRefusal?> {
        val (dest, why) = destination()
        if (dest == null) return null to why
        val volume = FreeUpRules.volumeRefusal(dest, volumes())
        if (volume == FreeUpRefusal.NOT_CONNECTED) noteAway(dest)
        return if (volume == null) dest to null else null to volume
    }

    /** What the rules offer now for [options]; null when the library or the ledger could not be read. Blocking. */
    fun choice(options: FreeUpOptions): FreeUpChoice? {
        val dest = destination().first ?: return null
        val items = (MediaSource.read(app) as? MediaRead.Items)?.items ?: return null
        val ledger = try {
            BackupStores.ledger(app).records(dest.target)
        } catch (e: LedgerFull) {
            Log.w(TAG, "choice: the backup's list could not be read")
            return null
        }
        val records = store.of(dest.target).associateBy { it.mediaId }
        val t = now
        // The cache a copy can be read back from goes with a restart of the phone, or with the drive unplugged.
        val settled = maxOf(t - SystemClock.elapsedRealtime(), store.awayAt(dest.volumeId))
        val facts = FreeUpFactsReader.read(app, items, t).copy(copiesSettledBeforeMs = settled)
        return FreeUpRules.offer(items, BackupStores.config(app).flow.value, dest, ledger, records, facts, options, t)
    }

    override suspend fun refusal(): FreeUpRefusal? = withContext(Dispatchers.IO) { refusalNow() }

    override suspend fun offer(options: FreeUpOptions): FreeUpOffer? = withContext(Dispatchers.IO) {
        // The numbers come from the ledger and the library: the drive is not woken for them.
        if (refusalNow(askDrive = false).let { it != null && it != FreeUpRefusal.NOT_CONNECTED }) return@withContext null
        val dest = destination().first ?: return@withContext null
        val choice = choice(options) ?: return@withContext null
        val t = now
        val checked = choice.candidates.filter { c -> store.get(dest.target, c.item.id)?.let { FreeUpRules.isValid(it, dest, t) } == true }
        FreeUpOffer(
            destination = dest,
            count = choice.candidates.size,
            bytes = choice.candidates.sumOf { it.item.sizeBytes },
            checked = checked.size,
            checkedBytes = checked.sumOf { it.item.sizeBytes },
            kept = choice.kept,
            backedUp = choice.backedUp,
        )
    }

    /** The choices are kept for the move that follows: it moves only what they and the rules offer then. */
    override fun startCheck(options: FreeUpOptions) {
        if (!store.saveOptions(options)) Log.w(TAG, "startCheck: the choices could not be kept, the move will move nothing")
        FreeUpScheduler.start(app, options)
    }

    override fun stopCheck() = FreeUpScheduler.stop(app)

    override fun checkState(): Flow<FreeUpCheckState> = FreeUpScheduler.state(app)

    override suspend fun summary(): FreeUpSummary = withContext(Dispatchers.IO) { FreeUpCounts.summary(store.all(), destination().first, now) }

    private fun mover(dest: FreeUpDestination, offered: Map<Long, Int>? = null) = FreeUpMover(
        store, local, DriveCopies.reader(app, dest), FreeUpRunning.global,
        elapsed = SystemClock::elapsedRealtime, sent = sent, current = ::current, offered = offered,
    )

    override suspend fun move(requests: TrashRequests, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult = withContext(Dispatchers.IO) {
        val refusal = refusalNow()
        val dest = destination().first
        if (refusal != null || dest == null) return@withContext MoveResult(endOf(refusal))
        // What a kill left is settled first, so the move starts from what MediaStore says.
        settle(dest)
        // What the rules offer now, with the choices of the check: an item checked, then put in an album, tagged or given a date, stays.
        // Without them nothing moves: the defaults can offer more than the check chose.
        val options = store.options() ?: run {
            Log.w(TAG, "move: the choices of the check could not be read, nothing moves")
            return@withContext MoveResult(MoveEnd.NOTHING_TO_MOVE)
        }
        val choice = choice(options) ?: run {
            Log.w(TAG, "move: the library or the backup's list could not be read, nothing moves")
            return@withContext MoveResult(MoveEnd.NOTHING_TO_MOVE)
        }
        mover(dest, choice.candidates.associate { it.item.id to it.groupSize }).move(requests, stop, progress).also {
            store.compact()
            Log.i(TAG, "move: ended ${it.end}, moved ${it.moved}, not moved ${it.notMoved}, changed ${it.changed}, in use ${it.inUse}, put back ${it.putBack}, waiting ${it.waiting}")
        }
    }

    private fun endOf(refusal: FreeUpRefusal?): MoveEnd = when (refusal) {
        FreeUpRefusal.LOCATION_ACCESS_OFF, FreeUpRefusal.NO_PHOTO_ACCESS -> MoveEnd.LOCATION_ACCESS_LOST
        FreeUpRefusal.NOT_CONNECTED, FreeUpRefusal.NO_GRANT -> MoveEnd.DESTINATION_GONE
        FreeUpRefusal.VAULT_IMPORT_OPEN, FreeUpRefusal.BACKUP_RUNNING -> MoveEnd.BUSY
        FreeUpRefusal.NO_DESTINATION, FreeUpRefusal.ON_THIS_PHONE, FreeUpRefusal.UNKNOWN_STORAGE, null -> MoveEnd.DESTINATION_CHANGED
    }

    private fun settle(dest: FreeUpDestination?) {
        try {
            val out = recovery.recover(dest)
            if (!out.busy) Log.i(TAG, "settle: back to candidate ${out.backToCandidate}, dropped ${out.dropped}, in Trash ${out.inTrash}, verified again ${out.backToVerified}, still moving ${out.stillMoving}, freed ${out.freed}, taken back ${out.takenBack}, left ${out.left}, changed ${out.changedWhileMoved}, unread ${out.unread}, not visible ${out.notVisible}")
        } catch (e: FreeUpStoreFull) {
            Log.w(TAG, "settle: the free-up list could not be written")
        }
    }

    override suspend fun putBack(requests: TrashRequests, batch: String): Int = withContext(Dispatchers.IO) {
        restorer().putBack(requests, batch).also { store.compact() }
    }

    override suspend fun recover(requests: TrashRequests?) = withContext(Dispatchers.IO) {
        val dest = destination().first
        settle(dest)
        // Taking a photo out of Trash needs no copy: it works with the destination forgotten or changed.
        if (requests != null) restorer().putBackChanged(requests)
        store.compact()
        Unit
    }

    /**
     * At the shell's start (design 3.3): settles what a kill left and, the first time in a process, takes out of Trash any photo
     * that changed while it was moved, whether or not the Free up screen is opened again (Android deletes Trash after 30 days).
     * Once a process, so a declined dialog is not asked again at every rotation; the Free up screen's [recover] asks again. A
     * start while a check runs does not use the ask up: the next start of the shell in this process tries again.
     */
    suspend fun recoverAtStart(requests: TrashRequests) =
        recover(requests.takeIf { !FreeUpRunning.global.busy && restoredAtStart.compareAndSet(false, true) })

    private val restoredAtStart = AtomicBoolean(false)

    /** The mover for what needs no copy: of the current destination, or with no drive when there is none. */
    private fun restorer(): FreeUpMover = destination().first?.let { mover(it) } ?: FreeUpMover(
        store, local, NoDrive, FreeUpRunning.global,
        elapsed = SystemClock::elapsedRealtime, sent = sent, current = { null to FreeUpRefusal.NO_DESTINATION },
    )

    override suspend fun noMatches(): List<FreeUpRecord> = withContext(Dispatchers.IO) { FreeUpCounts.noMatches(store.all(), destination().first) }

    override suspend fun backUpAgain(): Int = withContext(Dispatchers.IO) {
        val dest = destination().first ?: return@withContext 0
        val n = try {
            BackUpAgain.forget(BackupStores.ledger(app), store.all(), dest)
        } catch (e: LedgerFull) {
            Log.w(TAG, "backUpAgain: the backup's list could not be written")
            return@withContext 0
        }
        if (n > 0) BackupScheduler.start(app)
        n
    }

    override suspend fun freed(): List<FreeUpRecord> = withContext(Dispatchers.IO) { FreeUpCounts.freed(store.all()) }

    override suspend fun trashNote(ids: Collection<Long>): FreeUpTrashNote? = withContext(Dispatchers.IO) {
        val records = store.all()
        val named = destination().first
        // The drive is looked at only when it is mounted now; a listing, nothing read, so the confirm comes quickly.
        val looks = current().first?.let { dest -> FreeUpCounts.trashCopies(records, ids, dest).takeIf { it.isNotEmpty() }?.let { lookAt(dest, it) } }
        FreeUpCounts.trashNote(records, ids, named, looks)
    }

    /** [CopyReader.look] at [dest] for a confirm; null when the drive could not be read (then the confirm says it was not looked at). */
    private fun lookAt(dest: FreeUpDestination, copies: Map<String, Long>): Map<String, CopyLook>? = try {
        val reader = DriveCopies.reader(app, dest)
        reader.prepare()
        reader.look(copies)
    } catch (e: TargetUnavailable) {
        Log.i(TAG, "trashNote: drive not readable, ${copies.size} copies not looked at")
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "trashNote: look failed, ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "FreeUp"
    }
}
