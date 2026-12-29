package com.markfoundry.gallery.backup.cloud

import android.content.Context
import android.content.ContentResolver
import android.graphics.Bitmap
import android.util.Size
import com.markfoundry.gallery.backup.BackupOutcomes
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupTargetIds
import com.markfoundry.gallery.backup.LedgerFull
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.library.LibraryContents
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.backup.cloud.library.SegmentCache
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.cloud.share.ShareSigning
import com.markfoundry.gallery.backup.cloud.share.ShareTools
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.net.BucketConsent
import com.markfoundry.gallery.net.BucketCredentials
import com.markfoundry.gallery.net.BucketGateway
import com.markfoundry.gallery.net.BucketPolicy
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.vault.android.KeystoreDeviceKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** The cloud destination's files: `files/cloud.json` (the choices and the consent) and, in `no_backup/`, the sealed secrets, the index journal and the state (open uploads, last check, segment number). */
object CloudStores {
    @Volatile private var config: JsonFileState<CloudConfig>? = null

    fun config(context: Context): JsonFileState<CloudConfig> = config ?: synchronized(this) {
        config ?: configAt(File(context.applicationContext.filesDir, "cloud.json")).also { config = it }
    }

    internal fun configAt(file: File, writer: Executor = JsonFileState.SHARED_WRITER): JsonFileState<CloudConfig> =
        JsonFileState.ofObject(file, CloudConfig::fromJsonObject, CloudConfig::toJson, "version", CloudConfig.VERSION, writer)

    fun secrets(context: Context): CloudSecrets = CloudSecrets(File(context.applicationContext.noBackupFilesDir, SECRETS_FILE), KeystoreDeviceKey(KEY_ALIAS))

    fun journal(context: Context): File = File(context.applicationContext.noBackupFilesDir, JOURNAL_FILE)

    fun state(context: Context, stamp: String? = null): CloudState = CloudState(File(context.applicationContext.noBackupFilesDir, STATE_FILE), stamp)

    /** The ledger id of the bucket that is the backup's destination now, or null (a drive, or none). Opens a store: off the main thread. */
    fun currentBucket(context: Context): String? = BackupStores.config(context.applicationContext).flow.value.cloudTarget

    /**
     * What goes with the secrets once a setup is kept: the bucket's settings, the backup's destination, the old destination's retry and drive permission. It runs **inside the
     * setup's commit** (on its thread, off the main thread), so it is done whatever the page does meanwhile: a page cancelled by a change of language or font size cannot leave
     * new secrets under the old destination. "Only while charging", the saved copies' cap and "Skip files already backed up" are the user's rules for this phone:
     * setting up another bucket (Change) does not reset them.
     */
    fun keepNewDestination(context: Context, done: CloudConfig) {
        val app = context.applicationContext
        val backup = BackupStores.config(app)
        val old = backup.flow.value.treeUri
        config(app).update { done.copy(chargingOnly = it.chargingOnly, savedCapBytes = it.savedCapBytes, skipDuplicates = it.skipDuplicates) }
        backup.update { it.withCloud(BackupTargetIds.cloud(done.host, done.bucket, done.prefix), done.displayName) }
        // A retry the old destination's run asked for in its last moments: cancelled now that the choice is made (and refused if it comes later: it is bound to its destination).
        BackupScheduler.cancelRetries(app)
        if (old != null && DriveGrants.canRelease(old, DriveStores.grants(app).flow.value, null)) SafGrants.release(app, old)
        BackupOutcomes.consumed(app)
    }

    /**
     * What a destination leaves on the phone that belongs to its own keys (Stop using, a new destination), in this order (design 4): the restore is
     * stopped through its counted gate and waited for; then the cloud library's saved list, the restore's queue (first the hidden rows it names,
     * which the phone port deletes only when they are this app's own and still hidden, then the file) and both cache folders; then the index journal
     * and the state. A published file is never touched. A new destination calls this after its point of no return, so a restore that did not stop
     * is not waited for again and the files go all the same: that run saves no queue that is gone and writes no ledger row once stopped
     * ([RestoreQueueFile.save], the engine's write). Blocking: off the main thread.
     */
    fun forgetLocal(context: Context) {
        val app = context.applicationContext
        if (!RestoreScheduler.stopAndWait(app)) Log.w("CloudStores", "forgetLocal: the restore did not stop, its files go all the same")
        clearLocal(app)
    }

    /** [forgetLocal] with the restore stopped already. */
    private fun clearLocal(app: Context) {
        File(app.noBackupFilesDir, LIBRARY_DIR).deleteRecursively()
        try {
            RestoreScheduler.forgetQueue(RestoreScheduler.queueFile(app), AndroidRestorePhone(app))
        } catch (e: IOException) {
            // Its hidden rows were asked to go; a file that stays is no queue for the next destination (it is bound to this one's stamp).
            Log.w("CloudStores", "clearLocal: the restore queue could not be removed, ${e.javaClass.simpleName}")
        }
        RestoreScheduler.refresh(app)
        CloudCaches.forget(app)
        // The links this phone made and the share site are this destination's (docs/WEB_SHARING.md section 7): the links themselves keep working.
        ShareStores.forget(app)
        journal(app).delete()
        File(journal(app).parentFile, STATE_FILE).delete()
        File(journal(app).parentFile, "$STATE_FILE.tmp").delete()
    }

    /** How Stop using ended: [DONE]; [NO_ROOM], the phone had no room to clear the ledger; [RESTORE_RUNNING], the restore did not stop. Nothing is forgotten but on [DONE]. */
    enum class ForgetEnd { DONE, NO_ROOM, RESTORE_RUNNING }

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
        // A restore writes ledger rows of this destination: it is stopped (counted) and waited for, once, before the rows go. One that did not stop
        // forgets nothing: "try again", never a bucket forgotten under a run.
        if (!RestoreScheduler.stopAndWait(app)) return ForgetEnd.RESTORE_RUNNING
        // The one step that can fail (a ledger write on a full phone) goes first, so that a failure leaves the key and the code where they were: never a half-forgotten bucket.
        try {
            targetId?.let { BackupStores.ledger(app).clear(it) }
        } catch (e: LedgerFull) {
            return ForgetEnd.NO_ROOM
        }
        secrets(app).clear()
        clearLocal(app)
        return ForgetEnd.DONE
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
    const val JOURNAL_FILE = "cloud-index.journal"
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
 * Makes the pieces of a cloud run from what is saved. **The one place in the app that builds a [BucketGateway]**: with the
 * destination's own policy ([BucketPolicy.forDestination]) and the real transport ([JdkTransport]); `NetworkOnlyInNetTest` pins it.
 */
object CloudSession {
    /**
     * An S3 client for [config] with [credentials], that asks [consent] before every request and tries each one up to [maxTries] times. Null when the
     * saved host or bucket is not a valid destination.
     */
    fun client(config: CloudConfig, credentials: () -> BucketCredentials, consent: BucketConsent, stop: () -> Boolean = { false }, maxTries: Int = 5): S3Client? {
        val policy = BucketPolicy.forDestination(config.host, config.bucket) ?: return null
        return S3Client(BucketGateway(policy, JdkTransport(), consent, credentials, config.region), config.prefix, stop, maxTries = maxTries, log = AppLog)
    }

    /** The client for [config] with the saved [secrets]; when there is none the **loaded key and recovery code are wiped** (nothing keeps them after the run cannot start). */
    internal fun clientFor(config: CloudConfig, secrets: CloudSecrets.Saved, consent: BucketConsent, stop: () -> Boolean): S3Client? =
        client(config, { BucketCredentials(secrets.keyId, secrets.secret) }, consent, stop).also {
            if (it == null) {
                secrets.master.fill(0)
                secrets.code.wipe()
            }
        }

    sealed interface Made {
        class Ready(val target: BucketBackupTarget) : Made
        class Cannot(val why: CloudWhy) : Made
    }

    /** Why a run cannot start from what is saved, or null. Secrets that cannot be opened are their own reason: no request was made, so no bucket refused anything. */
    internal fun cannotStart(config: CloudConfig, secrets: CloudSecrets.Saved?): CloudWhy? = when {
        !config.configured -> CloudWhy.WRONG_ENDPOINT
        !config.allowed -> CloudWhy.NOT_ALLOWED
        // A folder name an older build let through (the form refuses it now): checked again on load, before anything is sent.
        CloudFormat.prefixClashes(config.prefix) -> CloudWhy.BAD_FOLDER
        secrets == null -> CloudWhy.NO_SECRETS
        // The secrets are for another destination than the one saved (a process death between keeping them and writing the choices, or an older file): never used for this one.
        secrets.targetId != BackupTargetIds.cloud(config.host, config.bucket, config.prefix) -> CloudWhy.NO_SECRETS
        // A master key of zeros (a setup an older build left half made) opens nothing and protects nothing: it is as good as no key.
        !CloudRepo.usable(secrets.master) -> CloudWhy.NO_SECRETS
        else -> null
    }

    /** The target of a run, from the saved choices and secrets; or why there is none. Consent is read again before every request, so withdrawing it stops the run. */
    fun target(context: Context, stop: () -> Boolean): Made {
        val app = context.applicationContext
        val config = CloudStores.config(app).flow.value
        val secrets = CloudStores.secrets(app).load()
        cannotStart(config, secrets)?.let {
            secrets?.master?.fill(0)
            secrets?.code?.wipe()
            return Made.Cannot(it)
        }
        checkNotNull(secrets)
        val consent = BucketConsent { host, bucket -> CloudStores.config(app).flow.value.consents(host, bucket) }
        val s3 = clientFor(config, secrets, consent, stop) ?: return Made.Cannot(CloudWhy.WRONG_ENDPOINT)
        val keys = CloudKeys(secrets.master)
        secrets.master.fill(0) // CloudKeys holds its own copy
        val privateFolders = PrivateFoldersStore.of(app)
        // The phone's records of this destination are stamped for this key and this place: a run that outlives a change of destination cannot leave its records for the next.
        val stamp = keys.stamp(BackupTargetIds.cloud(config.host, config.bucket, config.prefix))
        val state = CloudStores.state(app, stamp)
        val target = BucketBackupTarget(
            s3, keys, secrets.code, CloudIndex(s3, keys, CloudStores.journal(app), state, stamp = stamp), state,
            AndroidThumbnails(app), { source -> privateFolders.flow.value.isMarked(source.relativePath) }, CloudDestination(config.host, config.bucket, config.prefix),
            uploads = BucketBackupTarget.DEFAULT_UPLOADS,
            contents = if (config.skipDuplicates) contentsFor(app, config, secrets, keys, stamp, consent, stop) else null,
            log = AppLog,
        )
        return Made.Ready(target)
    }

    /**
     * What a run reads to skip files the bucket holds ("Skip files already backed up", docs/CLOUD_BACKUP.md 13.14): the cloud library's index, with its saved list
     * (`no_backup/cloud-library`, shared with the screens), over a read-only session of the run's own. The session has copies of the keys and the code (it wipes
     * its own once it has read), and its requests stop with the run's.
     */
    private fun contentsFor(app: Context, config: CloudConfig, secrets: CloudSecrets.Saved, keys: CloudKeys, stamp: String, consent: BucketConsent, stop: () -> Boolean): LibraryContents {
        val credentials = BucketCredentials(secrets.keyId, secrets.secret)
        val master = keys.master()
        val own = try {
            CloudKeys(master)
        } finally {
            master.fill(0)
        }
        val reader = CloudReader(
            makeClient = { s, tries -> checkNotNull(client(config, { credentials }, consent, { s() || stop() }, maxTries = tries)) },
            keys = own, code = secrets.code.copy(), stamp = stamp, targetId = BackupTargetIds.cloud(config.host, config.bucket, config.prefix), link = { DeviceLink.now(app) },
            log = AppLog,
        )
        val segments = SegmentCache(File(app.noBackupFilesDir, SegmentCache.ROOT), stamp, AppLog) { app.noBackupFilesDir.usableSpace }
        return LibraryContents(reader, LibraryIndex(reader, segments, log = AppLog), AppLog)
    }

    sealed interface ReaderMade {
        /** [share]: what links are made with over this session (docs/WEB_SHARING.md section 7), from the same saved secrets. */
        class Ready(val reader: CloudReader, val share: ShareTools) : ReaderMade
        class Cannot(val why: CloudWhy) : ReaderMade
    }

    /**
     * A read-only session of the destination for a screen (the cloud library, the viewer) or the restore job: the same saved choices, secrets and
     * reasons not to start as a run ([cannotStart]), its own clients with [CloudReader.INTERACTIVE_TRIES] tries per request, the consent read again before
     * every request, and [link] for the network rule. It is **closed when [scope] ends** (leaving the screen closes the open connection and wipes the keys).
     * Reads the saved files: off the main thread.
     */
    fun reader(context: Context, scope: CoroutineScope, link: () -> Link): ReaderMade {
        val job = requireNotNull(scope.coroutineContext[Job]) { "a reader is closed with its scope, which needs a Job" }
        val app = context.applicationContext
        val config = CloudStores.config(app).flow.value
        val secrets = CloudStores.secrets(app).load()
        val cannot = cannotStart(config, secrets) ?: if (BucketPolicy.forDestination(config.host, config.bucket) == null) CloudWhy.WRONG_ENDPOINT else null
        if (cannot != null) {
            secrets?.master?.fill(0)
            secrets?.code?.wipe()
            return ReaderMade.Cannot(cannot)
        }
        checkNotNull(secrets)
        val consent = BucketConsent { host, bucket -> CloudStores.config(app).flow.value.consents(host, bucket) }
        val credentials = BucketCredentials(secrets.keyId, secrets.secret)
        val keys = CloudKeys(secrets.master)
        secrets.master.fill(0) // CloudKeys holds its own copy
        val targetId = BackupTargetIds.cloud(config.host, config.bucket, config.prefix)
        val stamp = keys.stamp(targetId)
        val reader = CloudReader(
            makeClient = { stop, tries -> checkNotNull(client(config, { credentials }, consent, stop, maxTries = tries)) },
            keys = keys, code = secrets.code, stamp = stamp, targetId = targetId, link = link,
            lostIds = CloudStores.state(app, stamp).lostIds(),
            log = AppLog,
        )
        reader.closeWith(job)
        // A link's one write (the manifest) goes through a client of its own that ends with the session; its addresses are signed as the gateway sends a request.
        val share = ShareTools(
            writer = { name, bytes -> checkNotNull(client(config, { credentials }, consent, { reader.closed }, maxTries = CloudReader.INTERACTIVE_TRIES)).put(name, bytes) },
            signing = ShareSigning(credentials, config.region, checkNotNull(BucketPolicy.forDestination(config.host, config.bucket)).hostHeader, config.bucket, config.prefix),
        )
        return ReaderMade.Ready(reader, share)
    }
}
