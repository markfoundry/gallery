package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudErrors
import com.markfoundry.sealedbucket.backup.cloud.CloudFailure
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudSeal
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.RangedAnswer
import com.markfoundry.sealedbucket.backup.cloud.S3Client
import com.markfoundry.sealedbucket.backup.cloud.S3Error
import com.markfoundry.sealedbucket.backup.cloud.S3Head
import com.markfoundry.sealedbucket.backup.cloud.S3Object
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.Job

/** How the phone is connected now, as the library cares. Read when asked (the caller maps the phone's own state to it): no callback, no polling. */
enum class Link { UNMETERED, METERED, NONE }

/**
 * The read-only half of one [S3Client]: listings and GETs, and nothing that writes, hides or deletes, so a library, an open or a restore holds no way to
 * change the bucket. What the bucket or the network said comes out already classified ([CloudErrors.classify]): a [CloudFailure] for a refusal (the key,
 * the consent, no such bucket, the clock), an [InterruptedIOException] for a stop or a closed reader, and any other [IOException] as it was.
 */
@SealedBucketInternal
class BucketReads internal constructor(private val s3: S3Client, private val cancelled: (BucketReads) -> Unit = {}) {
    fun list(name: String, maxKeys: Int = 1000, token: String? = null): S3Client.Page = guard { s3.list(name, maxKeys, token) }

    fun listAll(name: String): List<S3Object> = guard { s3.listAll(name) }

    /** The bytes of [name], at most [limit] of them (more is an [S3Error] with the code `TooLarge`), or null when it is not there. */
    fun get(name: String, limit: Int): ByteArray? = guard { s3.get(name, limit = limit) }

    /** One ranged read; nothing is read from an answer that is not a 206. A missing object is an [S3Error] 404 here, not null. */
    fun getRanged(name: String, from: Long, toInclusive: Long): RangedAnswer = guard { s3.getRanged(name, from, toInclusive) }

    /** The length of [name] as a `HEAD` answers it now, or null when it is not there (a 404 here is the object, never the bucket). */
    fun head(name: String): S3Head? = guard { s3.head(name) }

    internal fun marker(): ByteArray? = guard { s3.getMarker() }

    internal fun keyObject(): ByteArray? = guard { s3.getKeyObject() }

    /**
     * Closes this client's open connection and refuses every later request of it, for good (a video's seek far away makes a new one). A wait it is
     * in between two tries (a `Retry-After` of up to a minute) ends too, within a slice of it.
     */
    fun cancel() {
        cancelled(this)
        s3.cancel()
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw CloudErrors.classify(e)
    }
}

/**
 * One read-only session of the bucket that is the destination now (docs/CLOUD_BACKUP.md section 13): its own clients (each request tried at most
 * [INTERACTIVE_TRIES] times, so a tile is never frozen behind the long back-off of a run), this phone's keys and the recovery code, and the
 * repository check of a visit ([check]). **It never writes**: not the key object, not `repo.json` (only a backup run repairs them), not anything else.
 *
 * [close] (leaving the screen; [closeWith] ties it to a coroutine) ends every request at once and for good, and wipes the keys and the code.
 * Keys are only used inside [withKeys] / [withMaster], which a close waits for, so a key is never read while it is being wiped.
 */
class CloudReader @SealedBucketInternal constructor(
    /** A new client of the destination that asks `stop` before each request and wait, with that many tries. */
    private val makeClient: (stop: () -> Boolean, maxTries: Int) -> S3Client,
    private val keys: CloudKeys,
    private val code: CloudCode,
    /** The phone's records of this destination are stamped with it (another key or place: another stamp). */
    val stamp: String,
    /** The ledger id of the destination ([com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud]). */
    val targetId: String,
    private val link: () -> Link,
    /** What the last backup check found missing in the bucket (read once, never written here). */
    val lostIds: Set<String> = emptySet(),
    private val log: CoreLog = CoreLog.None,
) : AutoCloseable {
    @Volatile var closed = false
        private set

    private val lock = ReentrantReadWriteLock()
    private val extra = CopyOnWriteArraySet<BucketReads>()

    /** The session's own client: the list and the thumbnails (one per library screen, never cancelled by the viewer). */
    val reads: BucketReads = BucketReads(makeClient({ closed }, INTERACTIVE_TRIES))

    /** A client of its own (one per opened video): cancelled with this session, or alone when [stop] says so or its [BucketReads.cancel] is called. */
    fun newReads(stop: () -> Boolean = { false }): BucketReads {
        if (closed) throw InterruptedIOException("the reader is closed")
        // Its own stop too: a cancelled client that waits between two tries lets go of its thread at once, not when the wait ends.
        val cancelled = AtomicBoolean(false)
        val reads = BucketReads(makeClient({ closed || cancelled.get() || stop() }, INTERACTIVE_TRIES)) {
            cancelled.set(true)
            extra.remove(it)
        }
        extra += reads
        // A close that ran between the look above and the add would miss it.
        if (closed) reads.cancel()
        return reads
    }

    /** The phone's network now, as the session's rule sees it: none once the session is closed. */
    fun link(): Link = if (closed) Link.NONE else link.invoke()

    /** Null when a request may go now: [allowMetered] is the user's tap for mobile data (this visit, or this file). */
    fun gate(allowMetered: Boolean): OpenWhy? = when {
        closed -> OpenWhy.CLOSED
        else -> when (link()) {
            Link.NONE -> OpenWhy.OFFLINE
            Link.METERED -> if (allowMetered) null else OpenWhy.NEEDS_METERED
            Link.UNMETERED -> null
        }
    }

    /** What the repository check found. */
    sealed interface RepoCheck {
        /** This phone's backup. [keyObjectMissing]: `k` is gone (the list is read with the phone's key; the next backup writes `k` again). */
        data class Ok(val keyObjectMissing: Boolean) : RepoCheck

        /** Not to be read: a newer format, a key object that does not open to this phone's key, connections off, a refused key ... */
        data class Refused(val why: CloudWhy) : RepoCheck

        /** The bucket did not answer after the client's tries: Try again (the code is kept for it). */
        data object Unreachable : RepoCheck

        data object Closed : RepoCheck
    }

    @Volatile private var checked: RepoCheck? = null

    /**
     * Once a visit, before anything else is read: `repo.json` (a `gcb` above 1 refuses, and nothing more is read), then `k` (4 KiB at most), opened with
     * the recovery code and compared with this phone's master key. A `k` that does not open to it is "a different backup"; a missing `k` is not a
     * refusal (the key is on the phone). **Nothing is written**, whatever is missing or damaged. The code is wiped once the answer is final; a bucket
     * that could not be reached keeps it for Try again. Blocking: off the main thread.
     */
    @Synchronized
    fun check(): RepoCheck {
        checked?.let { return it }
        if (closed) return RepoCheck.Closed
        val result = try {
            val marker = reads.marker()
            if (marker != null && CloudRepo.isNewer(marker)) {
                RepoCheck.Refused(CloudWhy.NEWER_FORMAT)
            } else {
                val obj = reads.keyObject()
                if (obj == null) RepoCheck.Ok(keyObjectMissing = true) else if (opensToThisPhone(obj)) RepoCheck.Ok(keyObjectMissing = false) else RepoCheck.Refused(CloudWhy.WRONG_CODE)
            }
        } catch (e: IOException) {
            when {
                closed || e is InterruptedIOException -> RepoCheck.Closed
                e is CloudFailure -> RepoCheck.Refused(e.why)
                else -> RepoCheck.Unreachable
            }
        }
        if (result is RepoCheck.Ok || result is RepoCheck.Refused) {
            checked = result
            code.wipe()
        }
        log.i(TAG, "check: ${result.javaClass.simpleName}")
        return result
    }

    /**
     * Null when [check] found this phone's backup: a screen's first read (a thumbnail, an original) asks this before its first request, so a different
     * backup or a newer format gets its own words instead of "damaged". The answer is kept once final, so later reads ask nothing. Blocking.
     */
    internal fun checkRefusal(): Pair<OpenWhy, CloudWhy?>? = when (val c = check()) {
        is RepoCheck.Ok -> null
        is RepoCheck.Refused -> OpenWhy.REFUSED to c.why
        RepoCheck.Unreachable -> OpenWhy.UNREACHABLE to null
        RepoCheck.Closed -> OpenWhy.CLOSED to null
    }

    private fun opensToThisPhone(obj: ByteArray): Boolean = withMaster { master ->
        if (!CloudRepo.usable(master)) return@withMaster false
        val opened = try {
            CloudRepo.unwrapMaster(code, obj)
        } catch (_: CloudCryptoException) {
            return@withMaster false
        }
        MessageDigest.isEqual(opened, master).also { opened.fill(0) }
    }

    /** [block] with this phone's keys. Throws [InterruptedIOException] when the session is closed; a close waits for it to end. No network inside. */
    @SealedBucketInternal
    fun <T> withKeys(block: (CloudKeys) -> T): T = lock.read {
        if (closed) throw InterruptedIOException("the reader is closed")
        block(keys)
    }

    /** [block] with a copy of the master key, wiped after. As [withKeys]. */
    @SealedBucketInternal
    fun <T> withMaster(block: (ByteArray) -> T): T = withKeys { k ->
        val master = k.master()
        try {
            block(master)
        } finally {
            master.fill(0)
        }
    }

    /** A whole small object (a thumbnail, a segment) of [kind] named by [id], opened into memory; [CloudCryptoException] when it does not open. */
    internal fun openSmall(kind: Int, id: ByteArray, bytes: ByteArray): ByteArray = withMaster { CloudSeal.open(it, kind, id, bytes) }

    /**
     * Ends the session when [job] ends (the screen's scope). The job may end on the main thread (a screen that stops cancels it there): the session
     * is closed at once (nothing more is asked of the bucket), and closing the connections and the wipe, which waits for a key in use, go to a
     * thread of their own.
     */
    fun closeWith(job: Job) {
        job.invokeOnCompletion {
            if (closed) return@invokeOnCompletion
            closed = true
            Thread({ release() }, "cloud-reader-close").apply { isDaemon = true }.start()
        }
    }

    /** Ends every request at once and for good, then wipes the keys and the code. On the caller's thread. */
    override fun close() {
        if (closed) return
        closed = true
        release()
    }

    private fun release() {
        try {
            // A client whose cancel throws (a host's own transport) stops neither the other clients' cancels nor the wipe.
            for (r in listOf(reads) + extra) {
                try {
                    r.cancel()
                } catch (_: RuntimeException) {
                }
            }
        } finally {
            lock.write {
                keys.wipe()
                code.wipe()
            }
        }
    }

    companion object {
        /** Tries per request of a screen: one wait (1 second, or the bucket's `Retry-After`) and no more. A run has 5 with back-off to 64 seconds. */
        const val INTERACTIVE_TRIES = 2
        private const val TAG = "CloudReader"

        /** What a failure of a read is to a screen: closed beats everything (a closed session's failures are its own end). */
        internal fun reasonOf(e: Throwable, closed: Boolean): Pair<OpenWhy, CloudWhy?> = when {
            closed || e is InterruptedIOException -> OpenWhy.CLOSED to null
            e is CloudFailure -> OpenWhy.REFUSED to e.why
            e is CloudCryptoException -> OpenWhy.DAMAGED to null
            e is S3Error && e.status == 404 -> OpenWhy.MISSING to null
            // A dropped connection, a 5xx after the tries, or an answer of no known kind: Try again.
            else -> OpenWhy.UNREACHABLE to null
        }
    }
}
