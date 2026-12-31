package com.markfoundry.gallery.freeup

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.library.BucketCopy
import com.markfoundry.sealedbucket.backup.cloud.library.BucketLook
import com.markfoundry.sealedbucket.backup.cloud.library.CopyCheck
import com.markfoundry.sealedbucket.backup.cloud.library.CopyCheckWhy
import com.markfoundry.sealedbucket.backup.cloud.library.CopyReadBack
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/**
 * Free up space for the bucket, on the phone (sealed-bucket/spec/CLOUD_DELETE.md section 11): the one place of Free up space that names the cloud
 * package. It makes [BucketSession]s over the package's read-only `CopyCheck` and says what the phone knows of the bucket now. Nothing here
 * writes to the bucket: the package's check holds only the read-only half of a session.
 *
 * [repository] is the phone's own repository; a debug harness gives one over a bucket of its own.
 */
object BucketCopies {
    @Volatile var repository: (Context) -> Repository = { CloudSession.phoneRepository(it) }

    /**
     * The object ids of [dest]'s cloud that Free up space must not count as backed up, read from this phone alone (no request, nothing
     * written): every id of a delete or an erase that waits to be sent (the package's read-only `waiting`), and every copy the backup's
     * list on this phone holds as deleted. Null when either cannot be read now: nothing is then vouched for. A drive has none. Blocking.
     */
    fun leaving(app: Context, dest: FreeUpDestination): Set<String>? {
        if (!dest.isBucket) return emptySet()
        return try {
            val waiting = repository(app).waiting() ?: return null
            waiting.leaving + BackupStores.ledgerOnUse(app).removed(dest.target).values.map { it.destPath.substringAfterLast('/') }
        } catch (e: IOException) {
            AppLog.w(TAG, "leaving: the saved requests could not be read, ${e.javaClass.simpleName}")
            null
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "leaving: the saved requests could not be read, ${e.javaClass.simpleName}")
            null
        }
    }

    private const val TAG = "FreeUp"

    /** The phone's network now: a bucket is checked on an unmetered one only (D12). */
    fun unmetered(app: Context): Boolean = DeviceLink.now(app) == Link.UNMETERED

    private fun link(app: Context): () -> Link = { DeviceLink.now(app) }

    private class PlaceKey(val config: CloudConfig, val target: String?, val secretsLength: Long, val secretsModified: Long) {
        override fun equals(other: Any?) = other is PlaceKey && other.config == config && other.target == target &&
            other.secretsLength == secretsLength && other.secretsModified == secretsModified
        override fun hashCode() = config.hashCode() * 31 + secretsLength.hashCode()
    }

    @Volatile private var placed: Pair<PlaceKey, BucketPlace>? = null

    /**
     * The repository's stamp for the bucket that is the destination now, or why it cannot be used: from the saved choices, the consent and
     * the secrets, no request. The secrets are opened once for each change of the choices or of the secrets file (a check asks before each
     * item). Blocking.
     */
    fun place(app: Context): BucketPlace {
        val secrets = File(app.noBackupFilesDir, CloudStores.SECRETS_FILE)
        val key = PlaceKey(CloudStores.config(app).flow.value, BackupStores.config(app).flow.value.cloudTarget, secrets.length(), secrets.lastModified())
        placed?.let { (k, p) -> if (k == key) return p }
        val repo = repository(app)
        val place = repo.cannotStart()?.let { BucketPlace(null, refusalOf(it)) } ?: BucketPlace(repo.stamp(), null)
        placed = key to place
        return place
    }

    /** The bucket's own answer before a check starts (no consent, the key, a newer format, another backup, a damaged marker or key object). One or two small reads. */
    fun probe(app: Context): FreeUpRefusal? {
        val job = SupervisorJob()
        return try {
            CopyCheck.refusalOf(repository(app), CoroutineScope(job + Dispatchers.IO), link(app), AppLog)?.let { refusalOf(it.why, it.refused) }
        } finally {
            job.cancel()
        }
    }

    sealed interface Opened {
        class Ready(val session: BucketSession) : Opened
        class Refused(val refusal: FreeUpRefusal) : Opened
    }

    /**
     * A session for [dest] (guards 1 and 4): the marker, the key object and the whole index read from the bucket now, for the object paths
     * [wanted]. A bucket that is not [dest] now (another place, another key: another stamp) is not checked. Close it after use. Blocking.
     */
    fun open(app: Context, dest: FreeUpDestination, wanted: Collection<String>, inFull: Boolean): Opened =
        open(repository(app), link(app), dest, wanted, inFull)

    /**
     * [open] over [repo], with the network as [link] says it. Each copy the session verifies is read back (guard 5): whole up to 32 MiB, a
     * bigger one by its first and last chunk unless [inFull] ([CopyReadBack]).
     */
    internal fun open(
        repo: Repository,
        link: () -> Link,
        dest: FreeUpDestination,
        wanted: Collection<String>,
        inFull: Boolean,
        wholeUpTo: Long = CopyReadBack.WHOLE_UP_TO,
    ): Opened {
        val job = SupervisorJob()
        val made = try {
            CopyCheck.of(repo, CoroutineScope(job + Dispatchers.IO), link, wanted, AppLog, CopyReadBack(wholeUpTo, inFull))
        } catch (t: Throwable) {
            job.cancel()
            throw t
        }
        return when (made) {
            is CopyCheck.Open.Cannot -> {
                job.cancel()
                Opened.Refused(refusalOf(made.why, made.refused))
            }
            is CopyCheck.Open.Ready -> {
                val check = made.check
                if (!isBucketOf(dest, check.targetId, check.stamp)) {
                    check.close()
                    job.cancel()
                    Opened.Refused(FreeUpRefusal.CLOUD_DESTINATION)
                } else {
                    Opened.Ready(Session(check, job) { link() == Link.UNMETERED })
                }
            }
        }
    }

    /** How much of each copy a check reads back ([CopyReadBack]): whole up to 32 MiB, a bigger item (a video, mostly) spot-checked unless [inFull]. */
    fun readBack(inFull: Boolean): CopyReadBack = CopyReadBack(inFull = inFull)

    /** A restore from the bucket is running: it adds photos to the library while Free up space would read it. Not known is running. */
    fun restoreRunning(context: Context): Boolean = try {
        WorkManager.getInstance(context.applicationContext).getWorkInfosByTag(RestoreScheduler.TAG).get()
            .any { it.state == WorkInfo.State.RUNNING }
    } catch (e: Exception) {
        true
    }

    /** Guard 1: [dest] is the bucket a session reads ([targetId]) under the repository it holds now ([stamp]). */
    internal fun isBucketOf(dest: FreeUpDestination, targetId: String, stamp: String): Boolean =
        dest.isBucket && targetId == dest.target && stamp.isNotBlank() && FreeUpRules.BUCKET_STAMP + stamp == dest.stamp

    private class Session(private val check: CopyCheck, private val job: Job, private val unmeteredNow: () -> Boolean) : BucketSession {
        override fun verify(objectPath: String, size: Long, stop: () -> Boolean): BucketRead = when (val c = check.verify(objectPath, size, stop)) {
            is BucketCopy.Whole -> check.readBackOf(objectPath).let { seen ->
                val level = when {
                    seen == null -> ReadLevel.NONE
                    seen.whole -> ReadLevel.WHOLE
                    else -> ReadLevel.SPOT
                }
                BucketRead.Whole(Fingerprint(c.size, c.sha256), seen?.tag.orEmpty(), level, seen?.parts.orEmpty().map { CopyPart(it.offset, it.length, it.sha256) })
            }
            BucketCopy.Missing -> BucketRead.Missing
            is BucketCopy.OtherSize -> BucketRead.OtherSize(c.size)
            BucketCopy.NotSame -> BucketRead.NotSame
            BucketCopy.NoHash -> BucketRead.NoHash
            BucketCopy.NotChecked -> BucketRead.NotChecked
        }

        override fun look(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> = copyLooks(check.look(wholes(expected), tags))

        override fun lookStrict(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> = copyLooks(check.look(wholes(expected), tags, strict = true))

        override fun lookAfter(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> = copyLooks(check.lookAfter(wholes(expected), tags))

        private fun wholes(expected: Map<String, Fingerprint>) = expected.mapValues { (_, f) -> BucketCopy.Whole(f.size, f.sha256) }

        private fun copyLooks(looks: Map<String, BucketLook>): Map<String, CopyLook> = looks.mapValues { (_, l) ->
            when (l) {
                BucketLook.THERE -> CopyLook.THERE
                BucketLook.MISSING -> CopyLook.MISSING
                BucketLook.OTHER_SIZE -> CopyLook.OTHER_SIZE
                BucketLook.NOT_CHECKED -> CopyLook.NOT_CHECKED
            }
        }

        override fun unmetered(): Boolean = unmeteredNow()

        override fun close() {
            check.close()
            job.cancel()
        }
    }

    internal fun refusalOf(why: CopyCheckWhy, refused: CloudWhy?): FreeUpRefusal = when (why) {
        CopyCheckWhy.OFFLINE, CopyCheckWhy.METERED -> FreeUpRefusal.BUCKET_OFFLINE
        CopyCheckWhy.UNREACHABLE, CopyCheckWhy.CLOSED -> FreeUpRefusal.BUCKET_UNREACHABLE
        CopyCheckWhy.REPOSITORY_DAMAGED -> FreeUpRefusal.BUCKET_REPOSITORY_DAMAGED
        CopyCheckWhy.LIST_DAMAGED -> FreeUpRefusal.BUCKET_LIST_DAMAGED
        CopyCheckWhy.REFUSED -> refused?.let(::refusalOf) ?: FreeUpRefusal.CLOUD_DESTINATION
    }

    internal fun refusalOf(why: CloudWhy): FreeUpRefusal = when (why) {
        CloudWhy.NOT_ALLOWED -> FreeUpRefusal.BUCKET_NO_CONSENT
        CloudWhy.WRONG_KEY -> FreeUpRefusal.BUCKET_WRONG_KEY
        CloudWhy.NEWER_FORMAT -> FreeUpRefusal.BUCKET_NEWER_FORMAT
        CloudWhy.WRONG_CODE -> FreeUpRefusal.BUCKET_OTHER_BACKUP
        CloudWhy.NO_CONNECTION -> FreeUpRefusal.BUCKET_UNREACHABLE
        else -> FreeUpRefusal.CLOUD_DESTINATION
    }

    /** The backup's own words for the refusals that are the bucket's (sealed-bucket/spec/CLOUD_DELETE.md 13.2: "the existing CloudWhy words"), or null. */
    fun words(refusal: FreeUpRefusal): String? {
        val why = when (refusal) {
            FreeUpRefusal.BUCKET_NO_CONSENT -> CloudWhy.NOT_ALLOWED
            FreeUpRefusal.BUCKET_WRONG_KEY -> CloudWhy.WRONG_KEY
            FreeUpRefusal.BUCKET_NEWER_FORMAT -> CloudWhy.NEWER_FORMAT
            FreeUpRefusal.BUCKET_OTHER_BACKUP -> CloudWhy.WRONG_CODE
            else -> return null
        }
        val m = BackupMessages.cloud(why, BackupResult(BackupEnd.Stopped, 0, 0, 0, 0, 0))
        return "${m.title}. ${m.body}"
    }
}
