package com.markfoundry.gallery.freeup

import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.ProcessDialogs
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.vault.VaultInbox
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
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

        override fun trash(items: List<MediaItem>) = actions.trashForFreeUp(items)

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
    private val recovery = FreeUpRecovery(
        store, local, FreeUpRunning.global, startedElapsed, elapsed = SystemClock::elapsedRealtime, sent = sent, otherTrashAt = { InAppTrash.lastAt(app) },
    )

    private val now: Long get() = System.currentTimeMillis()

    /** The backup's destination now: a drive's tree, or a bucket with its repository's stamp ([BucketCopies.place], no request). */
    fun destination(): Pair<FreeUpDestination?, FreeUpRefusal?> = destinationOf(BackupStores.config(app).flow.value)

    private fun destinationOf(config: BackupConfig): Pair<FreeUpDestination?, FreeUpRefusal?> {
        return FreeUpRules.destinationOf(config, bucket = if (config.isCloud) BucketCopies.place(app) else null)
    }

    /** [destination], and the backup's bucket when it cannot be used now ([FreeUpRules.refusedOf]), from one read of the choices. */
    private fun placeNow(): Pair<FreeUpDestination?, RefusedBucket?> {
        val config = BackupStores.config(app).flow.value
        val place = destinationOf(config)
        return place.first to FreeUpRules.refusedOf(config, place)
    }

    /** The backup goes to a bucket now. */
    private fun toBucket(): Boolean = BackupStores.config(app).flow.value.isCloud

    /**
     * The storage volumes Android lists now (cards and USB drives included, mounted or not); null when it does not answer (no storage
     * service, or an error): then nothing is known, the drive counts as not connected and no unplug is noted.
     */
    fun volumes(): List<StorageVolumeInfo>? = try {
        app.getSystemService(StorageManager::class.java)?.storageVolumes?.map {
            StorageVolumeInfo(it.uuid, it.isPrimary, it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY)
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "volumes: the storage list could not be read, ${e.javaClass.simpleName}")
        null
    }

    /** `Settings.Global.BOOT_COUNT`: which start of the phone this is; null when it cannot be read. */
    private fun boot(): Int? = try {
        Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
    } catch (e: RuntimeException) {
        null
    }

    /** A backup is inside its work, or its worker runs. */
    fun backupRunning(): Boolean = !BackupRunning.global.awaitIdle(0) || FreeUpScheduler.backupWorkRunning(app)

    /**
     * [refusal], blocking. The destination's volume must be mounted now and not the phone's own ([FreeUpRules.volumeRefusal]); with
     * [askDrive] the drive's root is also asked once whether it answers; it is never listed.
     */
    fun refusalNow(askDrive: Boolean = true): FreeUpRefusal? = if (toBucket()) bucketRefusalNow(askDrive) else FreeUpRules.refusalOf(
        destination(),
        volume = ::volumeNow,
        photoAccess = { MediaAccess.current(app) != Access.NONE },
        locationAccess = { local.canReadOriginals },
        grant = { SafGrants.canWrite(app, it.treeUri) },
        // Photos offered to the Vault are in the library in the clear until the import ends: nothing is freed meanwhile.
        vaultOpen = { VaultImportHold.isOpen(app) || VaultInbox.shared.count.value > 0 },
        backupRunning = ::backupRunning,
        reachable = if (askDrive) ({ DriveSource.isReachable(app, it.treeUri) }) else null,
    )

    /**
     * [refusalNow] for a bucket (sealed-bucket/spec/CLOUD_DELETE.md 13.2): no consent, photo access, location access, the Vault, a backup or a restore
     * running, an unmetered network; with [askBucket] the bucket's own answer about the key, the format and the backup it holds (`repo.json`
     * and `k`, no index). Damage in the list is found by the check itself.
     */
    private fun bucketRefusalNow(askBucket: Boolean): FreeUpRefusal? = FreeUpRules.bucketRefusalOf(
        destination(),
        photoAccess = { MediaAccess.current(app) != Access.NONE },
        locationAccess = { local.canReadOriginals },
        vaultOpen = { VaultImportHold.isOpen(app) || VaultInbox.shared.count.value > 0 },
        busy = { backupRunning() || BucketCopies.restoreRunning(app) },
        unmetered = { BucketCopies.unmetered(app) },
        probe = if (askBucket) ({ BucketCopies.probe(app) }) else null,
    )

    /** [FreeUpRules.volumeRefusal] now, noting an unplug when Android's answer shows one ([FreeUpRules.unplugSeen]). */
    private fun volumeNow(dest: FreeUpDestination): FreeUpRefusal? {
        val volumes = volumes()
        val refusal = FreeUpRules.volumeRefusal(dest, volumes)
        if (FreeUpRules.unplugSeen(volumes, refusal)) noteAway(dest)
        return refusal
    }

    /** The drive is not mounted now: a copy written before this can no longer be read back from the phone's memory. */
    private fun noteAway(dest: FreeUpDestination) {
        try {
            store.markAway(dest.volumeId, now, boot() ?: -1)
        } catch (e: RuntimeException) {
            Log.w(TAG, "noteAway: not kept, ${e.javaClass.simpleName}")
        }
    }

    /** The destination as `backup.json` and the mounted volumes say now (the mover asks before every batch). */
    fun current(): Pair<FreeUpDestination?, FreeUpRefusal?> {
        val (dest, why) = destination()
        if (dest == null) return null to why
        // A bucket has no volume: its stamp says whether it is still the same repository; the network is the session's to judge.
        if (dest.isBucket) return dest to null
        val volume = volumeNow(dest)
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
        val settled = FreeUpRules.settledBefore(t, SystemClock.elapsedRealtime(), boot(), store.awayAt(dest.volumeId))
        val facts = FreeUpFactsReader.read(app, items, t).copy(copiesSettledBeforeMs = settled)
        // A copy with a delete from the cloud that waits, or deleted there already, is not a backup: its photo is offered as little as one never backed up.
        return FreeUpRules.offer(items, BackupStores.config(app).flow.value, dest, FreeUpRules.stillBackedUp(ledger, BucketCopies.leaving(app, dest)), records, facts, options, t)
    }

    override suspend fun refusal(): FreeUpRefusal? = withContext(Dispatchers.IO) { refusalNow() }

    override suspend fun offer(options: FreeUpOptions): FreeUpOffer? = withContext(Dispatchers.IO) {
        // The numbers come from the ledger and the library: the drive is not woken for them.
        if (refusalNow(askDrive = false).let { it != null && !it.offline }) return@withContext null
        val dest = destination().first ?: return@withContext null
        val choice = choice(options) ?: return@withContext null
        val t = now
        // Checked as far as these choices ask: a spot-checked copy is checked again once Check videos in full is on.
        val checked = choice.candidates.filter { c -> store.get(dest.target, c.item.id)?.let { FreeUpRules.isValid(it, dest, t, options.checkVideosInFull, quick = options.method == CheckMethod.QUICK) } == true }
        // A bucket's copies are read back by the check (guard 5): what that downloads for those not checked yet, and how many are spot-checked.
        val ids = checked.mapTo(HashSet()) { it.item.id }
        val unchecked = if (dest.isBucket) choice.candidates.filter { it.item.id !in ids } else emptyList()
        // The Quick check takes a copy with an upload record on the cloud's word and reads back one in FreeUpLimits.QUICK_WINDOW of them; the rest as ever.
        val quick = if (options.method == CheckMethod.QUICK) unchecked.filter { FreeUpRules.uploadProof(it.record) != null && FreeUpRules.quickTakes(it.item.sizeBytes, options.checkVideosInFull) } else emptyList()
        val quickIds = quick.mapTo(HashSet()) { it.item.id }
        val toRead = unchecked.filter { it.item.id !in quickIds }.map { it.item.sizeBytes }
        val back = BucketCopies.readBack(options.checkVideosInFull)
        val sampled = (quick.sumOf { back.bytesFor(it.item.sizeBytes) } + FreeUpLimits.QUICK_WINDOW - 1) / FreeUpLimits.QUICK_WINDOW
        FreeUpOffer(
            destination = dest,
            count = choice.candidates.size,
            bytes = choice.candidates.sumOf { it.item.sizeBytes },
            checked = checked.size,
            checkedBytes = checked.sumOf { it.item.sizeBytes },
            kept = choice.kept,
            backedUp = choice.backedUp,
            readBackBytes = toRead.sumOf(back::bytesFor) + sampled,
            spotChecked = toRead.count(back::spotChecks),
            quickCount = quick.size,
            quickFullCount = if (options.method == CheckMethod.QUICK) toRead.size else 0,
        )
    }

    /**
     * The choices are kept for the move that follows (it moves only what they and the rules offer then), off the main thread, and
     * the check is started after the write. Choices other than the ones kept before replace a check that runs or waits to retry
     * ([FreeUpRules.replacesCheck]); the same choices again leave it alone. When the write fails the check ends NO_ROOM at its
     * start and the move moves nothing.
     */
    override fun startCheck(options: FreeUpOptions) {
        work.launch {
            val before = store.options()
            if (!store.saveOptions(options)) Log.w(TAG, "startCheck: the choices could not be kept, the check ends at its start")
            FreeUpScheduler.start(app, options, replace = FreeUpRules.replacesCheck(before, options))
        }
    }

    /** Where [startCheck] writes; a failure is logged, never thrown at the screen. */
    private val work = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "work: failed, ${e.javaClass.simpleName}") },
    )

    override fun stopCheck() = FreeUpScheduler.stop(app)

    override fun checkState(): Flow<FreeUpCheckState> = FreeUpScheduler.state(app)

    override suspend fun summary(): FreeUpSummary = withContext(Dispatchers.IO) {
        val (dest, refused) = placeNow()
        FreeUpCounts.summaryOf(store, dest, now, refused, leaving = if (dest == null) emptySet() else BucketCopies.leaving(app, dest))
    }

    /** The reader of [dest]'s copies when none is read: a drive's (it reads only when asked), or none for a bucket (its session is opened by [move]). */
    private fun readerOf(dest: FreeUpDestination): CopyReader = if (dest.isBucket) NoCopies(dest) else DriveCopies.reader(app, dest)

    private fun mover(dest: FreeUpDestination, offered: Map<Long, Int>? = null, counted: Set<Long>? = null, copies: CopyReader = readerOf(dest), inFull: Boolean, proofs: Map<Long, UploadProof>? = null) = FreeUpMover(
        store, local, copies, FreeUpRunning.global,
        elapsed = SystemClock::elapsedRealtime, sent = sent, current = ::current, offered = offered, counted = counted, inFull = inFull, proofs = proofs,
        otherTrashAt = { InAppTrash.lastAt(app) },
    )

    override suspend fun move(requests: TrashRequests, counted: Set<Long>, stop: () -> Boolean, progress: (MoveProgress) -> Unit): MoveResult = withContext(Dispatchers.IO) {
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
        // What the rules offer, read as far as the choices ask; of it only what the confirm counted moves.
        val plan = FreeUpRules.movePlan(options, choice.candidates)
        val bucket = if (dest.isBucket) {
            // The bucket's session for this move: the whole index read now, for the copies of the checked records (guards 4 and 6).
            when (val opened = BucketCopies.open(app, dest, store.of(dest.target).map { it.destPath }.toSet(), plan.inFull)) {
                is BucketCopies.Opened.Refused -> {
                    Log.i(TAG, "move: the bucket cannot be checked now, ${opened.refusal}")
                    return@withContext MoveResult(endOf(opened.refusal))
                }
                is BucketCopies.Opened.Ready -> BucketCopyReader(dest, opened.session) { BucketCopies.leaving(app, dest) }
            }
        } else {
            null
        }
        try {
            mover(dest, plan.offered, counted, bucket ?: readerOf(dest), plan.inFull, plan.proofs).move(requests, stop, progress).also {
                store.compact()
                Log.i(TAG, "move: ended ${it.end}, moved ${it.moved}, not moved ${it.notMoved}, changed ${it.changed}, in use ${it.inUse}, put back ${it.putBack}, waiting ${it.waiting}, copy gone ${it.copyGone}")
            }
        } finally {
            bucket?.close()
        }
    }

    private fun endOf(refusal: FreeUpRefusal?): MoveEnd = when (refusal) {
        FreeUpRefusal.LOCATION_ACCESS_OFF, FreeUpRefusal.NO_PHOTO_ACCESS -> MoveEnd.LOCATION_ACCESS_LOST
        FreeUpRefusal.NOT_CONNECTED, FreeUpRefusal.NO_GRANT, FreeUpRefusal.BUCKET_OFFLINE, FreeUpRefusal.BUCKET_UNREACHABLE -> MoveEnd.DESTINATION_GONE
        FreeUpRefusal.VAULT_IMPORT_OPEN, FreeUpRefusal.BACKUP_RUNNING -> MoveEnd.BUSY
        FreeUpRefusal.NO_DESTINATION, FreeUpRefusal.ON_THIS_PHONE, FreeUpRefusal.UNKNOWN_STORAGE, FreeUpRefusal.IN_ANDROID_FOLDER,
        FreeUpRefusal.CLOUD_DESTINATION, FreeUpRefusal.BUCKET_NO_CONSENT, FreeUpRefusal.BUCKET_WRONG_KEY, FreeUpRefusal.BUCKET_NEWER_FORMAT,
        FreeUpRefusal.BUCKET_OTHER_BACKUP, FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED, FreeUpRefusal.BUCKET_LIST_DAMAGED, null,
        -> MoveEnd.DESTINATION_CHANGED
    }

    private fun settle(dest: FreeUpDestination?): RecoveryOutcome {
        return try {
            val out = recovery.recover(dest)
            if (!out.busy) Log.i(TAG, "settle: back to candidate ${out.backToCandidate}, dropped ${out.dropped}, in Trash ${out.inTrash}, verified again ${out.backToVerified}, still moving ${out.stillMoving}, freed ${out.freed}, taken back ${out.takenBack}, left ${out.left}, changed ${out.changedWhileMoved}, unread ${out.unread}, not visible ${out.notVisible}, maybe changed then trashed ${out.changedThenTrashed}")
            out
        } catch (e: FreeUpStoreFull) {
            Log.w(TAG, "settle: the free-up list could not be written")
            RecoveryOutcome()
        }
    }

    override suspend fun lookAfterMoves(): LookAgain = withContext(Dispatchers.IO) {
        val (where, refused) = placeNow()
        AfterMoveLook.again(store, where, refused) { dest, paths ->
            // Looks only (a HEAD each): nothing is read back, so how far a read-back goes does not matter.
            AfterMoveLook.lookOnce(store, dest, paths, BucketCopies.unmetered(app), FreeUpRunning.global, { BucketCopies.leaving(app, dest) }) { d, p -> BucketCopies.open(app, d, p, inFull = false) }
        }.also { Log.i(TAG, "lookAfterMoves: $it") }
    }

    override suspend fun putBackNotLooked(requests: TrashRequests): PutBackResult = withContext(Dispatchers.IO) {
        settle(destination().first)
        restorer().putBackNotLooked(requests).also { store.compact() }
    }

    override suspend fun putBack(requests: TrashRequests, batch: String): PutBackResult = withContext(Dispatchers.IO) {
        // What a full disk or a kill left MOVING is settled first, so a photo in Trash is under its record when Put them back looks.
        settle(destination().first)
        restorer().putBack(requests, batch).also { store.compact() }
    }

    override suspend fun recover(requests: TrashRequests?) = withContext(Dispatchers.IO) {
        val dest = destination().first
        // Held by a check or a move: nothing was settled, and the store is left to the job that holds it.
        if (settle(dest).busy) return@withContext
        // Taking a photo out of Trash needs no copy: it works with the destination forgotten or changed.
        if (requests != null) restorer().putBackChanged(requests)
        store.compact()
    }

    /**
     * At the shell's start (design 3.3): settles what a kill left and, once a process, how many photos that changed while they were
     * moved are still in Trash, for the shell to say why and then put them back ([putBackChanged]) before Android's dialog; [filed]
     * gets those the settle filed as maybe moved after they changed, which are only said. No request goes out from here. See [StartUp].
     */
    suspend fun recoverAtStart(filed: (count: Int, endsSec: Long) -> Unit, offer: (Int) -> Boolean): Int =
        withContext(Dispatchers.IO) { startUp.run(filed, offer).also { store.compact() } }

    /** [recoverAtStart] with no word of the photos filed as maybe moved after they changed. */
    suspend fun recoverAtStart(offer: (Int) -> Boolean): Int = recoverAtStart(filed = { _, _ -> }, offer = offer)

    private val startUp = StartUp(settle = { settle(destination().first) }, changedInTrash = { restorer().changedInTrash().size })

    /** The photos that changed while moved, out of Trash. Their count. */
    suspend fun putBackChanged(requests: TrashRequests): Int = withContext(Dispatchers.IO) { restorer().putBackChanged(requests).also { store.compact() } }

    /**
     * The start-up put back, [FreeUpLimits.START_LINE_MS] after the shell showed [recoverAtStart]'s line, in the shell's scope (the
     * request needs that screen). Unless its Restore request went out or none is left, the next start offers again
     * ([StartUp.putBackOnce]), also when the screen closes first.
     */
    suspend fun putBackAtStart(requests: TrashRequests) = startUp.putBackOnce(FreeUpLimits.START_LINE_MS, startPutBack(requests))

    /** [putBackAtStart] launched in the shell's [scope], started even if that scope was cancelled meanwhile ([StartUp.launchPutBack]). */
    fun putBackAtStart(scope: CoroutineScope, requests: TrashRequests): Job =
        startUp.launchPutBack(scope, FreeUpLimits.START_LINE_MS, startPutBack(requests))

    private fun startPutBack(requests: TrashRequests): suspend (() -> Unit) -> Boolean = { sent ->
        withContext(Dispatchers.IO) { restorer().putBackChangedAtStart(requests, sent).also { store.compact() } }
    }

    /** The mover for what needs no copy (it only puts back, so how far a copy was read does not matter): of the current destination, or with no drive when there is none. */
    private fun restorer(): FreeUpMover = destination().first?.let { mover(it, inFull = false) } ?: FreeUpMover(
        store, local, NoDrive, FreeUpRunning.global,
        elapsed = SystemClock::elapsedRealtime, sent = sent, current = { null to FreeUpRefusal.NO_DESTINATION }, inFull = false,
    )

    override suspend fun noMatches(): List<FreeUpRecord> = withContext(Dispatchers.IO) { FreeUpCounts.noMatches(store.all(), destination().first) }

    override suspend fun backUpAgain(): Int = withContext(Dispatchers.IO) {
        val dest = destination().first ?: return@withContext 0
        // A bucket's copy of an unchanged file has the same name: a backup would find it there again, not make a new one beside it.
        if (dest.isBucket) return@withContext 0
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

    override suspend fun trashNote(ids: Collection<Long>): FreeUpTrashNote? = withContext(Dispatchers.IO) { note(ids, look = false) }

    override suspend fun trashLook(ids: Collection<Long>): FreeUpTrashNote? = withContext(Dispatchers.IO) { note(ids, look = true) }

    override suspend fun savedOptions(): FreeUpOptions? = withContext(Dispatchers.IO) { store.options() }

    override suspend fun quickStopped(): Boolean = withContext(Dispatchers.IO) { store.quickStopped() }

    /**
     * The confirm's note: the records against their rows in Trash (one query), a record whose row is not the one it put there made
     * [FreeUpState.LEFT] for good; with [look], the drive's listing too when it is mounted now (nothing is read in full).
     */
    private fun note(ids: Collection<Long>, look: Boolean): FreeUpTrashNote? {
        val all = store.all()
        val wanted = ids.toHashSet()
        // The records the note is made of, as FreeUpCounts.trashNote takes them (MOVING too: it makes the note unknown).
        val asked = FreeUpCounts.atDelete(all, ids)
        if (asked.isEmpty()) return null
        val rows = try {
            local.rows(asked.map { it.ref })
        } catch (e: IOException) {
            // MediaStore did not answer: which of them are still the photos it moved cannot be told, so the confirm asks and says so.
            return FreeUpTrashNote(0, "", unknown = true)
        }
        val notOurs = FreeUpCounts.notOursAnyMore(asked, ids, rows)
        if (notOurs.isNotEmpty()) {
            try {
                store.put(notOurs)
            } catch (e: FreeUpStoreFull) {
                Log.w(TAG, "trashNote: ${notOurs.size} records could not be written")
            }
        }
        val gone = notOurs.mapTo(HashSet()) { it.storeKey }
        val records = asked.filter { it.storeKey !in gone }
        val (named, refused) = placeNow()
        // A bucket's copies are looked at only by a check of its whole list: the confirm says they were not looked at now.
        val looks = if (!look) null else current().first?.takeIf { !it.isBucket }?.let { dest ->
            FreeUpCounts.trashCopies(records, ids, dest, rows).takeIf { it.isNotEmpty() }?.let { lookAt(dest, it) }
        }
        return FreeUpCounts.trashNote(records, ids, named, looks, rows, refused)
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
