package com.markfoundry.gallery.backup.cloud

import android.content.Context
import android.content.ContentResolver
import android.graphics.Bitmap
import android.util.Size
import com.markfoundry.gallery.backup.BackupOutcomes
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupWatch
import com.markfoundry.gallery.backup.BigFiles
import com.markfoundry.gallery.backup.CloudAuto
import com.markfoundry.gallery.cloudgrid.CloudHidden
import com.markfoundry.gallery.cloudgrid.CloudHiddenStore
import com.markfoundry.gallery.cloudgrid.PreviewKeeper
import com.markfoundry.gallery.cloudgrid.PreviewPasses
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteScheduler
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteStatus
import com.markfoundry.gallery.backup.cloud.removal.DeleteNotes
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.selected.SelectedBackups
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketPolicy
import com.markfoundry.sealedbucket.net.BucketTransport
import com.markfoundry.sealedbucket.net.JdkTransport
import com.markfoundry.gallery.vault.android.KeystoreDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.BackupOptions
import com.markfoundry.sealedbucket.backup.cloud.BackupParts
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.BucketSetup
import com.markfoundry.sealedbucket.backup.cloud.CloudBackup
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.CloudState
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.Destination
import com.markfoundry.sealedbucket.backup.cloud.Host
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.SecretWrap
import com.markfoundry.sealedbucket.backup.cloud.ThumbnailMaker
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor

/** The cloud destination's files: `files/cloud.json` (the choices and the consent) and, in `no_backup/`, the sealed secrets, the index journal and the state (open uploads, last check, segment number). */
object CloudStores {
    @Volatile private var config: JsonFileState<CloudConfig>? = null

    fun config(context: Context): JsonFileState<CloudConfig> = config ?: synchronized(this) {
        config ?: configAt(File(context.applicationContext.filesDir, "cloud.json")).also { config = it }
    }

    internal fun configAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<CloudConfig> =
        JsonFileState.ofObject(file, CloudConfig::fromJsonObject, CloudConfig::toJson, "version", CloudConfig.VERSION, writer)

    fun secrets(context: Context): CloudSecrets = CloudSecrets(File(context.applicationContext.noBackupFilesDir, SECRETS_FILE), KeystoreDeviceKey(KEY_ALIAS))

    fun state(context: Context, stamp: String? = null): CloudState = CloudState(File(context.applicationContext.noBackupFilesDir, STATE_FILE), stamp)

    /** The ledger id of the bucket that is the backup's destination now, or null (a drive, or none). Opens a store: off the main thread. */
    fun currentBucket(context: Context): String? = BackupStores.config(context.applicationContext).flow.value.cloudTarget

    /**
     * What goes with the secrets once a setup is kept: the bucket's settings, the backup's destination, the old destination's retry and drive permission. It runs **inside the
     * setup's commit** (on its thread, off the main thread), so it is done whatever the page does meanwhile: a page cancelled by a change of language or font size cannot leave
     * new secrets under the old destination. "Only while charging", the saved copies' cap and "Skip files already backed up" are the user's rules for this phone:
     * setting up another bucket (Change) does not reset them. The recovery code's confirmation is not one of them: it starts from what the setup says ([CloudConfig.withRulesOf]).
     */
    fun keepNewDestination(context: Context, done: CloudConfig) {
        val app = context.applicationContext
        // The previews of photos moved to the bucket that is being left are fetched no more.
        PreviewPasses.phone.stop()
        PreviewKeeper.phoneIfAny()?.forget()
        val backup = BackupStores.config(app)
        val old = backup.flow.value.treeUri
        config(app).update { done.withRulesOf(it) }
        backup.update { it.withCloud(BackupTargetIds.cloud(done.host, done.bucket, done.prefix), done.displayName) }
        // A retry the old destination's run asked for in its last moments: cancelled now that the choice is made (and refused if it comes later: it is bound to its destination).
        BackupScheduler.cancelRetries(app)
        // The automatic backup's own work exists from now on ("Back up automatically", on unless the user turned it off).
        // The setup page said that the backup starts by itself: the one-time notice for older setups is not for this phone.
        // And what was learnt of the line to the old destination (files cut, the size, a slice with nothing copied) is not this one's.
        // (Marked as told only when the switch is on: the page says it only then.)
        val auto = config(app).flow.value.autoBackup
        BackupWatch.store(app).update { s -> BigFiles.forgotten(if (s.autoToldAtMs == 0L && auto) s.copy(autoToldAtMs = System.currentTimeMillis()) else s) }
        CloudAuto.ensure(app)
        if (old != null && DriveGrants.canRelease(old, DriveStores.grants(app).flow.value, null)) SafGrants.release(app, old)
        BackupOutcomes.consumed(app)
    }

    /**
     * What a destination leaves on the phone that belongs to its own keys (Stop using, a new destination), in this order (design 4): the restore is
     * stopped through its counted gate and waited for; then the cloud library's saved list, the restore's queue (first the hidden rows it names,
     * which the phone port deletes only when they are this app's own and still hidden, then the file), both cache folders and the links; then the
     * index journal and the state. A published file is never touched. A new destination calls this after its point of no return, so a restore that did not stop
     * is not waited for again and the files go all the same: that run saves no queue that is gone and writes no ledger row once stopped
     * (the restore engine's rule). **The work that applies deletes is stopped and waited for too, and kept out until the
     * files are gone** ([CloudDeleteScheduler.stopAndHold]): a run in flight would go on writing to the old cloud and make its journal, state
     * and records again. Blocking: off the main thread.
     */
    fun forgetLocal(context: Context) {
        val app = context.applicationContext
        if (!RestoreScheduler.stopAndWait(app)) Log.w("CloudStores", "forgetLocal: the restore did not stop, its files go all the same")
        try {
            if (!CloudDeleteScheduler.stopAndHold(app)) Log.w("CloudStores", "forgetLocal: a delete run did not stop, its files go all the same")
            clearLocal(app)
        } finally {
            CloudDeleteScheduler.release()
        }
    }

    /**
     * [forgetLocal] with the restore stopped already: the package's ([Repository.forgetLocal], in the design's order) through the phone port, which
     * deletes a hidden row only when it is this app's own and still hidden; then the restore's card shows the queue gone.
     */
    private fun clearLocal(app: Context) {
        // First: a pass that keeps the previews of a move is ended and waited for, so it asks that bucket for no more and writes no
        // thumbnail back after the caches are gone.
        PreviewPasses.phone.stop()
        PreviewKeeper.phoneIfAny()?.forget()
        CloudSession.phoneRepository(app).forgetLocal(AndroidRestorePhone(app))
        // What was removed from Photos names objects of that destination only (docs/CLOUD_GRID.md): none is kept for the next one.
        CloudHiddenStore.of(app).update { CloudHidden() }
        // The notes of this phone's own deletes (sizes, the last result) are that destination's too.
        File(app.noBackupFilesDir, DeleteNotes.FILE_NAME).delete()
        CloudDeleteStatus.refreshSoon(app)
        RestoreScheduler.refresh(app)
    }

    /**
     * How Stop using ended: [DONE]; [NO_ROOM], the phone had no room to clear the ledger; [RESTORE_RUNNING], the restore did not stop;
     * [DELETE_RUNNING], a run that applies deletes did not stop; [UNAVAILABLE], the format layer cannot be used, so the saved key would only
     * look lost; [KEPT], what was asked about is not so any more ([forgetLeftKey]). Nothing is forgotten but on [DONE].
     */
    enum class ForgetEnd { DONE, NO_ROOM, RESTORE_RUNNING, UNAVAILABLE, DELETE_RUNNING, KEPT }

    /**
     * Everything this phone keeps for a cloud destination except the choices in `files/cloud.json` (the caller resets those): the key, the code
     * and the master key, the index journal and the state, and the backup ledger's rows of [targetId] (they say what was copied to that
     * bucket: a later backup to it must look again). **False when nothing was forgotten** (no room to clear the ledger, or a restore that did not
     * stop: [forgetNow] says which).
     */
    fun forget(context: Context, targetId: String?): Boolean = forgetNow(context, targetId) == ForgetEnd.DONE

    /** [forget], saying how it ended. Blocking: off the main thread (up to [RestoreScheduler.stopAndWait]'s wait, once). */
    fun forgetNow(context: Context, targetId: String?): ForgetEnd {
        val app = context.applicationContext
        // Never the phone's only copy of the key and the code while the format layer cannot read them (Repository.canForgetKeys).
        if (!CloudSession.phoneRepository(app).canForgetKeys()) return ForgetEnd.UNAVAILABLE
        // A restore writes ledger rows of this destination: it is stopped (counted) and waited for, once, before the rows go. One that did not stop
        // forgets nothing: "try again", never a bucket forgotten under a run.
        if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING
        // A run that applies deletes writes to this cloud, and to its journal, state, records and ledger rows on this phone: its work is
        // cancelled, it is waited for, and nothing of it starts again until everything below is gone. One that did not stop forgets nothing.
        try {
            if (!CloudDeleteScheduler.stopAndHold(app)) return ForgetEnd.DELETE_RUNNING
            // The one step that can fail (a ledger write on a full phone) goes first, so that a failure leaves the key and the code where they were: never a half-forgotten bucket.
            try {
                targetId?.let { BackupStores.ledger(app).clear(it) }
            } catch (e: LedgerFull) {
                return ForgetEnd.NO_ROOM
            }
            // The selections that waited for this bucket go with its rows, before its journal does (clearLocal): a kill in between must not leave files
            // marked as sent with no journal, which would read as "listed" if the same place is set up later.
            targetId?.let { SelectedBackups.forgetDestination(app, it) }
            CloudSession.phoneRepository(app).forgetKeys()
            clearLocal(app)
            return ForgetEnd.DONE
        } finally {
            CloudDeleteScheduler.release()
        }
    }

    /**
     * The setup page's own Stop using: a key this phone keeps while **no destination is saved**, so there are no rows or selections of one to clear (the
     * next setup clears its own place's). The waits can take a minute, in which a key that did not open may open again: [stillAsked] is asked
     * right before the key goes, and false keeps everything ([ForgetEnd.KEPT]). Blocking: off the main thread.
     */
    fun forgetLeftKey(context: Context, stillAsked: () -> Boolean): ForgetEnd {
        val app = context.applicationContext
        if (!CloudSession.phoneRepository(app).canForgetKeys()) return ForgetEnd.UNAVAILABLE
        if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING
        try {
            if (!CloudDeleteScheduler.stopAndHold(app)) return ForgetEnd.DELETE_RUNNING
            if (!stillAsked()) return ForgetEnd.KEPT
            CloudSession.phoneRepository(app).forgetKeys()
            clearLocal(app)
            // Choices that a setup cut short may have left go as with the Back up page's Stop using.
            config(app).update { CloudConfig() }
            return ForgetEnd.DONE
        } finally {
            CloudDeleteScheduler.release()
        }
    }

    /**
     * The backup ledger's rows of [targetId]: they belong to the files of another repository, or to a bucket that is forgotten. A restore writes this
     * destination's ledger rows (a setup of the same place for another repository has the same id): it is stopped (counted) and waited for first,
     * and one that did not stop throws [RestoreDidNotStop] with nothing cleared (the setup then keeps nothing, and says why). Blocks: off the main thread.
     */
    fun forgetLedger(context: Context, targetId: String) {
        if (!RestoreScheduler.stopAndWait(context.applicationContext)) throw RestoreDidNotStop()
        BackupStores.ledger(context.applicationContext).clear(targetId)
    }

    const val SECRETS_FILE = "cloud-secrets.bin"
    const val STATE_FILE = "cloud-state.json"

    /** The cloud library's saved list (`no_backup/cloud-library`, the index's segment cache): it is this destination's, and goes with it. */
    const val LIBRARY_DIR = "cloud-library"
    const val KEY_ALIAS = "photos_cloud_device"
}

/** A restore that was asked to stop is still inside its run after the wait: nothing that a run could write over was cleared ([CloudStores.forgetLedger]). */
class RestoreDidNotStop : IOException("the restore did not stop")

/** A thumbnail of about 320 px from the library's own cache (`ContentResolver.loadThumbnail`: a frame for a video), as JPEG. Null when the system cannot make one. */
class AndroidThumbnails(context: Context) : ThumbnailMaker {
    private val resolver: ContentResolver = context.applicationContext.contentResolver

    override fun make(source: BackupSource): ByteArray? {
        val bitmap = try {
            resolver.loadThumbnail(MediaStoreReader.uriOf(source), Size(SIDE, SIDE), null)
        } catch (e: IOException) {
            return null
        } catch (e: SecurityException) {
            return null
        }
        try {
            val out = ByteArrayOutputStream(32 * 1024)
            return if (bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) out.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val SIDE = 320
        const val QUALITY = 80
    }
}

/**
 * Makes the pieces of a cloud run and of a session from what is saved. **The one place in the app that builds a [BucketGateway]** ([doors]): with the
 * destination's own policy ([BucketPolicy.forDestination]) and the real transport ([JdkTransport]); `NetworkOnlyInNetTest` pins it.
 */
object CloudSession {
    /**
     * The app's doors to a bucket: for each client a new gateway with the destination's own policy, a transport of its own (so a cancel closes only that
     * client's connections) and [consent], asked before every request. Null for a host or bucket that is not a valid destination.
     */
    fun doors(consent: BucketConsent): BucketDoors = harnessDoors?.invoke(consent) ?: BucketDoors { to, access ->
        BucketPolicy.forDestination(to.host, to.bucket)?.let { BucketGateway(it, JdkTransport(), consent, access, to.region) }
    }

    /**
     * Doors of a debug harness's own, asked in place of the app's: the rebuild drill's local bucket on an emulator (docs/REBUILD_DRILL.md), so the real
     * worker, setup and library run against it. Null in every build's own code: only `app/src/debug` sets it, and `CloudSessionWiringTest` pins that
     * nothing in main does.
     */
    @Volatile internal var harnessDoors: ((BucketConsent) -> BucketDoors)? = null

    /**
     * The network the Rust engine sends over, one for each of its clients: the plain transport, since the engine signs every request and asks the
     * consent itself. A harness with doors of its own must give its network too ([harnessTransports]): its requests never reach the real one.
     */
    internal fun transports(): BucketTransport = harnessTransports?.invoke() ?: if (harnessDoors != null) error("a harness with no network of its own") else JdkTransport()

    /** [harnessDoors] for the engine: the debug harness's network, null in every build's own code. */
    @Volatile internal var harnessTransports: (() -> BucketTransport)? = null

    private fun placeOf(config: CloudConfig) = Destination(config.host, config.bucket, config.prefix, config.region)

    /** The destination [config] saves, or null while its form was never filled in. */
    internal fun destinationOf(config: CloudConfig): Destination? = if (config.configured) placeOf(config) else null

    sealed interface Made {
        class Ready(val run: CloudBackup) : Made
        class Cannot(val why: CloudWhy) : Made
    }

    /**
     * The repository of the destination [config] saves: the choices are read at each call, and the consent again before every request. [doors]: the
     * app's own ([CloudSession.doors]), and [transports] the engine's network; a debug harness gives **both**, to a bucket of its own.
     */
    internal fun repository(config: () -> CloudConfig, keep: File, cache: File, wrap: SecretWrap, doors: (BucketConsent) -> BucketDoors = ::doors, transports: () -> BucketTransport = ::transports): Repository {
        val consent = BucketConsent { host, bucket -> config().consents(host, bucket) }
        return Repository(Host(keep, cache, wrap, doors(consent), consent, AppLog, android.os.SystemClock::elapsedRealtime, transports)) { destinationOf(config()) }
    }

    /** The repository of the destination this phone saves: its no-backup folder, its cache folder and the Keystore key the secrets are sealed with. */
    internal fun phoneRepository(context: Context): Repository {
        val app = context.applicationContext
        return repository({ CloudStores.config(app).flow.value }, app.noBackupFilesDir, app.cacheDir, KeystoreDeviceKey(CloudStores.KEY_ALIAS))
    }

    /** One run, from the saved choices and secrets; or why there is none. Consent is read again before every request, so withdrawing it stops the run. */
    fun target(context: Context, stop: () -> Boolean): Made {
        val app = context.applicationContext
        val privateFolders by lazy { PrivateFoldersStore.of(app) }
        val parts = BackupParts(AndroidThumbnails(app), { source -> privateFolders.flow.value.isMarked(source.relativePath) }, { DeviceLink.now(app) })
        val options = BackupOptions(skipDuplicates = CloudStores.config(app).flow.value.skipDuplicates)
        return when (val made = phoneRepository(app).backup(parts, options, stop)) {
            is Repository.Backup.Ready -> Made.Ready(made.run)
            is Repository.Backup.Cannot -> Made.Cannot(made.why)
        }
    }

    /**
     * The setup of a destination (sealed-bucket/spec/FORMAT.md section 6): the app's doors with [consent], which the setup gives for exactly the host and bucket of
     * its form, and the secrets file a run reads (`no_backup/`, sealed by the device key).
     */
    fun setup(context: Context, consent: BucketConsent): BucketSetup {
        val app = context.applicationContext
        return BucketSetup(Host(app.noBackupFilesDir, app.cacheDir, KeystoreDeviceKey(CloudStores.KEY_ALIAS), doors(consent), consent, AppLog, android.os.SystemClock::elapsedRealtime, ::transports))
    }
}
