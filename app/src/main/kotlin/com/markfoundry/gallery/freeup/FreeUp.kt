package com.markfoundry.gallery.freeup

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.backup.BackupRunning
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.LedgerFull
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

/** The screen's [MediaActions] as Free up space asks it: Trash and Restore requests, and how many dialogs were answered. */
fun MediaActions.freeUpRequests(): TrashRequests {
    val actions = this
    return object : TrashRequests {
        override val answered: Int get() = actions.answered
        override val unasked: Int get() = actions.unasked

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

    /** When this process first used Free up space (at the shell's start): a move whose answer was not seen waits two minutes from it. */
    private val startedMs = System.currentTimeMillis()
    private val recovery = FreeUpRecovery(store, local, FreeUpRunning.global, startedMs)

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
        val facts = FreeUpFactsReader.read(app, items, t)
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

    override fun startCheck(options: FreeUpOptions) = FreeUpScheduler.start(app, options)

    override fun stopCheck() = FreeUpScheduler.stop(app)

    override fun checkState(): Flow<FreeUpCheckState> = FreeUpScheduler.state(app)

    override suspend fun summary(): FreeUpSummary = withContext(Dispatchers.IO) { FreeUpCounts.summary(store.all(), destination().first, now) }

    private fun mover(dest: FreeUpDestination) = FreeUpMover(store, local, DriveCopies.reader(app, dest), FreeUpRunning.global)

    override suspend fun move(requests: TrashRequests, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult = withContext(Dispatchers.IO) {
        val refusal = refusalNow()
        val dest = destination().first
        if (refusal != null || dest == null) return@withContext MoveResult(endOf(refusal))
        // What a kill left is settled first, so the move starts from what MediaStore says.
        settle(dest)
        mover(dest).move(requests, stop, progress).also {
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
            if (!out.busy) Log.i(TAG, "settle: back to candidate ${out.backToCandidate}, dropped ${out.dropped}, in Trash ${out.inTrash}, verified again ${out.backToVerified}, still moving ${out.stillMoving}, freed ${out.freed}, taken back ${out.takenBack}, left ${out.left}, changed ${out.changedWhileMoved}, unread ${out.unread}")
        } catch (e: FreeUpStoreFull) {
            Log.w(TAG, "settle: the free-up list could not be written")
        }
    }

    override suspend fun putBack(requests: TrashRequests, batch: String): Int = withContext(Dispatchers.IO) {
        val dest = destination().first ?: return@withContext 0
        mover(dest).putBack(requests, batch).also { store.compact() }
    }

    override suspend fun recover(requests: TrashRequests?) = withContext(Dispatchers.IO) {
        val dest = destination().first
        settle(dest)
        if (requests != null && dest != null) mover(dest).putBackChanged(requests)
        store.compact()
        Unit
    }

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
        FreeUpCounts.trashNote(store.all(), ids, destination().first)
    }

    private companion object {
        const val TAG = "FreeUp"
    }
}
