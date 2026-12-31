package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryContents
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryParts
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRestoreList
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.SavedCopies
import com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache
import com.markfoundry.sealedbucket.backup.cloud.restore.ChunkBucket
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneSide
import com.markfoundry.sealedbucket.backup.cloud.restore.forgetQueue
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreJob
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreList
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreOpen
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreSession
import com.markfoundry.sealedbucket.backup.cloud.rust.RustFormat
import com.markfoundry.sealedbucket.backup.cloud.share.ShareSigning
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTools
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketDoor
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** What a run needs of the device besides the bucket: thumbnails, the private-folder rule, and the network now (for its read of the list). */
class BackupParts(val thumbnails: ThumbnailMaker, val isPrivate: (BackupSource) -> Boolean, val link: () -> Link)

/** [uploads] files at once (the target keeps it from 1 to `UploadSlots.MAX`); [skipDuplicates]: a file whose bytes the bucket holds is not uploaded again. */
class BackupOptions(val uploads: Int = BucketBackupTarget.DEFAULT_UPLOADS, val skipDuplicates: Boolean = true)

/**
 * The kept state of one destination on this device. Cheap to make and it **holds no key**: each call that needs the keys loads the secrets,
 * copies what it needs and wipes the rest. [destination] is read at each call. Every call reads the saved files: off the main thread.
 */
class Repository internal constructor(
    private val host: Host,
    private val destination: () -> Destination?,
    private val load: () -> CloudSecrets.Saved?,
) {
    constructor(host: Host, destination: () -> Destination?) : this(host, destination, CloudSecrets(File(host.keep, RepoFiles.SECRETS), host.wrap)::load)

    sealed interface Target {
        class Ready(val target: KeyedTarget) : Target
        class Cannot(val why: CloudWhy) : Target
    }

    /** [whyNot], and one log line, the kind of failure only, when the format layer cannot be used. */
    private fun why(to: Destination?, saved: CloudSecrets.Saved?): CloudWhy? = whyNot(to, host.consent, saved).also {
        if (it == CloudWhy.FORMAT_UNAVAILABLE) host.log.w(TAG, "why: the format layer cannot be used, ${RustFormat.unusable()}")
    }

    /** Whether the format layer can be used in this process. Its first call loads the library and runs the self-test: off the main thread. */
    fun formatUsable(): Boolean = RustFormat.usable()

    /** Whether [forgetKeys] may delete the saved key now: there is none, or the format layer can read it (an unusable one would make it look lost). */
    fun canForgetKeys(): Boolean = !secretsFile().isFile || RustFormat.usable()

    /** Why nothing can start from what is saved, or null ([whyNot]). No request is made. */
    fun cannotStart(): CloudWhy? {
        val to = destination()
        val saved = load()
        return try {
            why(to, saved)
        } finally {
            saved?.wipe()
        }
    }

    // The links this device made and the share site.
    /** The list of links and the share site of the destination, with [doors] to the share service. Holds no key, as this does not. */
    fun links(doors: ShareDoors): ShareLinks = ShareLinks(host, destination, load, doors)

    /** The stamp the device's records of this key and place carry, or null when nothing could start from what is saved. */
    fun stamp(): String? {
        val to = destination()
        val saved = load() ?: return null
        return try {
            if (why(to, saved) != null) {
                null
            } else {
                val keys = CloudKeys(saved.master)
                try {
                    keys.stamp(checkNotNull(to).targetId)
                } finally {
                    keys.wipe()
                }
            }
        } finally {
            saved.wipe()
        }
    }

    /**
     * What the requests saved on this device ask of this place and no run has settled yet, **read only**: [leaving], the ids of every request to delete
     * or to erase now (until a run settles one, the list in the bucket may still call its item live); [comingBack], the ids of every put back.
     * [begun]: those of both a run has started on (its line is recorded or stored, or its put back was begun): the bucket may hold the change
     * already, so a host must never call one of them "not sent".
     */
    class Waiting(val leaving: Set<String>, val comingBack: Set<String>, val begun: Set<String> = emptySet())

    /**
     * [Waiting], read from the saved queue of this key and place, or null when nothing could start from what is saved (it is then not known). **It
     * writes nothing, opens no door and can cause no delete**: a host asks it before it vouches for a copy in the bucket (Free up space), because an
     * item with a delete that waits is hidden, and later erased, by the next run, whatever the bucket says of it now.
     */
    fun waiting(): Waiting? {
        val to = destination()
        val saved = load() ?: return null
        return try {
            if (why(to, saved) != null) return null
            val keys = CloudKeys(saved.master)
            try {
                val targetId = checkNotNull(to).targetId
                val rows = RemovalQueue(File(host.keep, RepoFiles.removalQueue(targetId)), keys, keys.stamp(targetId)).rows()
                val (back, away) = rows.partition { it.action == RemovalAction.PUT_BACK }
                val begun = rows.flatMapTo(LinkedHashSet()) { r -> r.items.filter { it.step == RemovalStep.MARKED || it.wrote != null || it.claimed }.map { it.id } }
                Waiting(away.flatMapTo(LinkedHashSet()) { r -> r.items.map { it.id } }, back.flatMapTo(LinkedHashSet()) { r -> r.items.map { it.id } }, begun)
            } finally {
                keys.wipe()
            }
        } finally {
            saved.wipe()
        }
    }

    // The restore to the phone.

    /**
     * The restore of this destination ([RestoreJob]): its queue in [Host.keep], and runs over [reader] sessions whose list is the library's index (its
     * saved list shared with the screens), read on mobile data only when the queue allowed it. The ports of [parts] are asked when a run needs them.
     */
    fun restore(parts: LibraryHost): RestoreJob {
        val file = File(host.keep, RepoFiles.RESTORE_QUEUE)
        return RestoreJob(file, parts.phone, parts.ledger, host.log) { scope ->
            when (val made = reader(scope, parts.link)) {
                is Reader.Cannot -> RestoreOpen.Cannot(made.why)
                is Reader.Ready -> {
                    val reader = made.reader
                    val bucket = ChunkBucket(reader)
                    RestoreOpen.Ready(RestoreSession(reader.stamp, reader.targetId, bucket, { restoreList(reader, file) }, bucket::idOf))
                }
            }
        }
    }

    private fun restoreList(reader: CloudReader, queue: File): RestoreList {
        val allowMetered = RestoreQueueFile(queue, reader.stamp).load()?.allowMetered == true
        val segments = SegmentCache(File(host.keep, RepoFiles.LIBRARY), reader.stamp, host.log) { host.keep.usableSpace }
        return LibraryRestoreList(LibraryIndex(reader, segments, log = host.log), allowMetered)
    }

    /**
     * The target of a run, or why there is none. The host's doors must ask the consent again before every request (`BucketGateway` does; the
     * package cannot make them), so that withdrawing it stops the run. Whatever throws on the way (a host's consent or doors, a file that cannot be
     * read) leaves no loaded key and no door open.
     */
    fun backupTarget(parts: BackupParts, options: BackupOptions = BackupOptions(), stop: () -> Boolean): Target {
        val to = destination()
        val saved = load()
        var s3: S3Client? = null
        var keys: CloudKeys? = null
        var contents: LibraryContents? = null
        try {
            why(to, saved)?.let {
                saved?.wipe()
                return Target.Cannot(it)
            }
            checkNotNull(to)
            checkNotNull(saved)
            s3 = client(to, { BucketCredentials(saved.keyId, saved.secret) }, stop) ?: run {
                // Nothing keeps the loaded key and code once the run cannot start.
                saved.wipe()
                return Target.Cannot(CloudWhy.WRONG_ENDPOINT)
            }
            keys = CloudKeys(saved.master)
            saved.master.fill(0) // CloudKeys holds its own copy
            // The device's records of this destination are stamped for this key and this place: a run that outlives a change of destination cannot leave its records for the next.
            val stamp = keys.stamp(to.targetId)
            val state = CloudState(File(host.keep, RepoFiles.STATE), stamp)
            // Read by every run that has files to write, for what was deleted from the backup; copies are looked for through it only when asked.
            contents = contentsFor(to, saved, keys, stamp, parts.link, stop)
            val target = BucketBackupTarget(
                s3, keys, saved.code, CloudIndex(s3, keys, File(host.keep, RepoFiles.JOURNAL), state, stamp = stamp), state,
                parts.thumbnails, parts.isPrivate, CloudDestination(to.host, to.bucket, to.prefix),
                uploads = options.uploads,
                contents = contents.takeIf { options.skipDuplicates },
                log = host.log,
                listSource = contents,
                unlistedAt = { SegmentCache(File(host.keep, RepoFiles.LIBRARY), stamp, host.log) { host.keep.usableSpace }.manifest()?.unlistedAtMs ?: 0L },
            )
            return Target.Ready(target)
        } catch (t: Throwable) {
            // No target holds them: the loaded key and code, the run's keys and the list's session go, and every door opened is closed.
            saved?.wipe()
            keys?.wipe()
            contents?.close()
            s3?.cancel()
            throw t
        }
    }

    /** The writer of deletions for this destination, or why there is none. [close] ends its requests and wipes its keys. */
    @SealedBucketInternal
    sealed interface RemovalsOpen {
        class Ready(val removals: Removals, private val closing: () -> Unit) : RemovalsOpen, AutoCloseable {
            override fun close() = closing()
        }

        class Cannot(val why: CloudWhy) : RemovalsOpen
    }

    /**
     * **Not host API, and no screen calls it yet**: the one way to [Removals], the only writer of deletions (spec/CLOUD_DELETE.md section 5). Held back behind
     * [SealedBucketInternal] until the screens that confirm a delete exist; a source scan in the app holds that nothing there opts in to it. Its files are
     * stamped for this key and this place, as a run's are, so a request can never follow a change of destination, **and they are files of this place
     * alone** ([RepoFiles.removalQueue]): what waits for one place is never written over while another is in use.
     */
    @SealedBucketInternal
    fun removals(ledger: com.markfoundry.sealedbucket.backup.BackupLedger, settled: RemovalSettled = RemovalSettled.None, stop: () -> Boolean = { false }): RemovalsOpen {
        val to = destination()
        val saved = load()
        var s3: S3Client? = null
        var keys: CloudKeys? = null
        try {
            why(to, saved)?.let {
                saved?.wipe()
                return RemovalsOpen.Cannot(it)
            }
            checkNotNull(to)
            checkNotNull(saved)
            val door = host.doors.open(to) { BucketCredentials(saved.keyId, saved.secret) } ?: run {
                saved.wipe()
                return RemovalsOpen.Cannot(CloudWhy.WRONG_ENDPOINT)
            }
            val client = S3Client(door, to.prefix, stop, log = host.log, clock = BucketClock(host.elapsedMs))
            s3 = client
            val own = CloudKeys(saved.master)
            keys = own
            saved.master.fill(0) // CloudKeys holds its own copy
            val stamp = own.stamp(to.targetId)
            val state = CloudState(File(host.keep, RepoFiles.STATE), stamp)
            val removals = Removals(
                client, own, saved.code, CloudIndex(client, own, File(host.keep, RepoFiles.JOURNAL), state, stamp = stamp), state,
                RemovalQueue(File(host.keep, RepoFiles.removalQueue(to.targetId)), own, stamp), RemovalState(File(host.keep, RepoFiles.removalRecords(to.targetId)), stamp),
                ledger, to.targetId, saved.keyId, settled = settled, log = host.log,
            )
            return RemovalsOpen.Ready(removals) {
                client.cancel()
                own.wipe()
                saved.wipe()
            }
        } catch (t: Throwable) {
            saved?.wipe()
            keys?.wipe()
            s3?.cancel()
            throw t
        }
    }

    /**
     * What a run reads to skip files the bucket holds (docs/CLOUD_BACKUP.md 13.14): the cloud library's index, with its saved list ([RepoFiles.LIBRARY],
     * shared with the screens), over a read-only session of the run's own. The session has copies of the keys and the code (it wipes its own once it
     * has read), and its requests stop with the run's.
     */
    private fun contentsFor(to: Destination, saved: CloudSecrets.Saved, keys: CloudKeys, stamp: String, link: () -> Link, stop: () -> Boolean): LibraryContents {
        val access = BucketCredentials(saved.keyId, saved.secret)
        val master = keys.master()
        val own = try {
            CloudKeys(master)
        } finally {
            master.fill(0)
        }
        val code = saved.code.copy()
        val reader = try {
            CloudReader(
                makeClient = { s, tries -> checkNotNull(client(to, { access }, { s() || stop() }, maxTries = tries)) },
                keys = own, code = code, stamp = stamp, targetId = to.targetId, link = link,
                log = host.log,
            )
        } catch (t: Throwable) {
            // Its client could not be made (the host's doors threw or gave none): no session holds the copies.
            own.wipe()
            code.wipe()
            throw t
        }
        val segments = SegmentCache(File(host.keep, RepoFiles.LIBRARY), stamp, host.log) { host.keep.usableSpace }
        return LibraryContents(reader, LibraryIndex(reader, segments, log = host.log), host.log)
    }

    /** A client of [to] over a new door of its own, so a cancel closes only its connections; null when the host may not reach [to]. */
    private fun client(to: Destination, access: () -> BucketCredentials, stop: () -> Boolean, maxTries: Int = 5): S3Client? =
        host.doors.open(to, access)?.let { S3Client(it, to.prefix, stop, maxTries = maxTries, log = host.log, clock = BucketClock(host.elapsedMs)) }

    // The read-only session of the screens and the restore: not host API ([library] and [restore] open it), held back for the package's tests.

    @SealedBucketInternal
    sealed interface Reader {
        /** [share]: what links are made with over this session (spec/WEB_SHARING.md section 7), from the same saved secrets. */
        class Ready(val reader: CloudReader, val share: ShareTools) : Reader
        class Cannot(val why: CloudWhy) : Reader
    }

    /**
     * A read-only session of the destination for a screen (the cloud library, the viewer) or the restore job: the reasons not to start of a run
     * ([whyNot], then no door to that place), its own clients with [CloudReader.INTERACTIVE_TRIES] tries per request, each over a new door of its own,
     * and [link] for the network rule. It is **closed when [scope] ends** (the open connection closes and the keys are wiped). Nothing it loaded
     * outlives a reason or a throw. Reads the saved files: off the main thread.
     */
    @SealedBucketInternal
    fun reader(scope: CoroutineScope, link: () -> Link): Reader = session(scope, link, Reader::Cannot) { reader, to, access ->
        // A link's one write (the manifest) goes through a client of its own that ends with the session. Its addresses are signed for
        // to.host, the Host header a door sends ([BucketDoors]; the app's destinations have no port, BucketEndpoint).
        val share = ShareTools(
            writer = { name, bytes -> checkNotNull(client(to, { access }, { reader.closed }, maxTries = CloudReader.INTERACTIVE_TRIES)).put(name, bytes) },
            signing = ShareSigning(access, to.region, to.host, to.bucket, to.prefix),
        )
        Reader.Ready(reader, share)
    }

    /** Free up space's session ([com.markfoundry.gallery.backup.cloud.library.CopyCheck]): a [reader] with nothing that can write (no [ShareTools]). */
    internal sealed interface CheckReader {
        class Ready(val reader: CloudReader) : CheckReader
        class Cannot(val why: CloudWhy) : CheckReader
    }

    /** The same session as [reader], and only its [CloudReader], whose reads cannot put, hide or delete anything. */
    internal fun checkReader(scope: CoroutineScope, link: () -> Link): CheckReader = session(scope, link, CheckReader::Cannot) { reader, _, _ -> CheckReader.Ready(reader) }

    /** The body of [reader] and [checkReader]: [cannot] for a reason, [ready] with the session (which a throw in it closes). */
    private fun <T> session(scope: CoroutineScope, link: () -> Link, cannot: (CloudWhy) -> T, ready: (CloudReader, Destination, BucketCredentials) -> T): T {
        val job = requireNotNull(scope.coroutineContext[Job]) { "a reader is closed with its scope, which needs a Job" }
        val to = destination()
        val saved = load()
        // The session's own client is made with the reader: its door is opened first, so a place the host may not reach is a reason and not a throw.
        val first = AtomicReference<BucketDoor?>(null)
        var keys: CloudKeys? = null
        var made: CloudReader? = null
        try {
            why(to, saved)?.let {
                saved?.wipe()
                return cannot(it)
            }
            checkNotNull(to)
            checkNotNull(saved)
            val access = BucketCredentials(saved.keyId, saved.secret)
            first.set(host.doors.open(to) { access } ?: run {
                saved.wipe()
                return cannot(CloudWhy.WRONG_ENDPOINT)
            })
            keys = CloudKeys(saved.master)
            saved.master.fill(0) // CloudKeys holds its own copy
            val stamp = keys.stamp(to.targetId)
            val reader = CloudReader(
                makeClient = { stop, tries -> S3Client(first.getAndSet(null) ?: checkNotNull(host.doors.open(to) { access }), to.prefix, stop, maxTries = tries, log = host.log, clock = BucketClock(host.elapsedMs)) },
                keys = keys, code = saved.code, stamp = stamp, targetId = to.targetId, link = link,
                lostIds = CloudState(File(host.keep, RepoFiles.STATE), stamp).lostIds(),
                log = host.log,
            )
            made = reader
            reader.closeWith(job)
            return ready(reader, to, access)
        } catch (t: Throwable) {
            // The session's close ends its clients and wipes its keys and code; before there is one, each piece is given up here.
            if (made != null) {
                made.close()
            } else {
                saved?.wipe()
                keys?.wipe()
                first.getAndSet(null)?.cancel()
            }
            throw t
        }
    }

    // The library visit and the caches of this device (Host.cache; the saved list in Host.keep).

    private val caches = LibraryCaches(host)

    /** One visit of the cloud library and its viewer over [parts]: its sessions are [reader]'s, its caches this device's. */
    fun library(parts: LibraryHost): LibraryVisit = LibraryVisit(libraryParts(parts), host.log)

    /** What [library] makes a visit of. Not host API: held back for the package's tests. */
    @SealedBucketInternal
    fun libraryParts(parts: LibraryHost): LibraryParts = caches.parts(parts, ::reader)

    /**
     * What the saved copies of the destination in use hold now ("N items, X MB saved on this phone"): copies kept under another key or place are not
     * counted, and go now. Nothing when nothing could start from what is saved ([stamp]). Reads the sealed key once: blocking, off the main thread.
     */
    fun savedCopies(cap: () -> Long): SavedCopies = stamp()?.let { caches.savedOf(it, cap) } ?: SavedCopies(0, 0)

    /** What is over a new [cap], or past its time, goes now. Blocking. */
    fun sweepSaved(cap: () -> Long) = caches.sweepSaved(cap)

    /**
     * What a killed process left open goes (once a process, never what is opened since), and every saved copy past its time. Blocking: the host runs it
     * on a thread of its own at its start and when it comes back to the front (a process that lives for days would otherwise keep a copy past its day).
     */
    fun sweepOpen(cap: () -> Long) = caches.sweepOpen(cap)

    /**
     * A removal settled and the purge time of [ids] has come: their saved thumbnails and copies go from this device now. The next read of the list would
     * sweep them too; this does not wait for one. Nothing when nothing could start from what is saved. Blocking.
     */
    fun forgetGone(ids: Set<String>, cap: () -> Long) {
        stamp()?.let { caches.forgetIds(it, ids, cap) }
    }

    /** "Clear saved copies": every kept original goes (what is open now reads from the bucket); they are kept again from the next open. Blocking. */
    fun clearSavedCopies() = caches.clearSaved()

    /** "Clear saved copies" with no visit open: the saved list, the saved thumbnails and every kept original go, as a visit's own Clear does. Blocking. */
    fun clearSaved() {
        caches.forgetSaved()
        caches.clearSaved()
    }

    // Forget: Stop using, a new destination (the host stops its restore first and clears its own ledger rows).

    /**
     * The key, the code and the master key this device keeps for the destination go ([RepoFiles.SECRETS]); the device key behind [Host.wrap] stays.
     * False, with nothing deleted, while the format layer cannot be used ([canForgetKeys]).
     */
    fun forgetKeys(): Boolean {
        if (!canForgetKeys()) return false
        CloudSecrets(secretsFile(), host.wrap).clear()
        return true
    }

    private fun secretsFile() = File(host.keep, RepoFiles.SECRETS)

    /**
     * What the device keeps for the destination besides its keys, in this order: the library's saved list; the restore's queue, first the hidden rows
     * it names (through [phone], which deletes only a hidden row of the host's own, so a published file stays), then the file; the caches (thumbnails,
     * saved copies, what is open); the links and the share site; then the index journal and the state; then the removal writer's queue and records
     * **of this place** (left behind, the same place set up again with the same key would apply the old requests and look at the old put backs
     * again). Another place's are not touched; with no destination known, every place's go. No key is read. A queue file that stays is
     * logged and the rest goes all the same: it is bound to this destination's stamp, so it is no queue for the next. Call with no restore running,
     * and with no removal run going.
     */
    fun forgetLocal(phone: PhoneSide) {
        File(host.keep, RepoFiles.LIBRARY).deleteRecursively()
        try {
            forgetQueue(File(host.keep, RepoFiles.RESTORE_QUEUE), phone)
        } catch (e: IOException) {
            host.log.w(TAG, "forgetLocal: the restore queue could not be removed, ${e.javaClass.simpleName}")
        }
        caches.forget()
        // The links this device made and the share site are this destination's (spec/WEB_SHARING.md section 7); forget opens no door.
        ShareLinks(host, destination, load) { _, _, _ -> null }.forget()
        File(host.keep, RepoFiles.JOURNAL).delete()
        File(host.keep, RepoFiles.STATE).delete()
        File(host.keep, "${RepoFiles.STATE}.tmp").delete()
        forgetRemovals(destination()?.targetId)
    }

    /** The requests that wait and the purge's records of the place [targetId] go; null: no place is in use, and those of every place go. */
    private fun forgetRemovals(targetId: String?) {
        val names = if (targetId != null) {
            listOf(RepoFiles.removalQueue(targetId), RepoFiles.removalRecords(targetId)).flatMap { listOf(it, "$it.tmp") }
        } else {
            host.keep.list()?.filter(RepoFiles::isRemovalFile).orEmpty()
        }
        val stayed = names.count { name -> File(host.keep, name).let { it.exists() && !it.delete() } }
        if (stayed > 0) host.log.w(TAG, "forgetLocal: $stayed removal files could not be removed")
    }

    companion object {
        private const val TAG = "Repository"

        /**
         * Why nothing can start from [to], [consent] and the secrets [saved] that were loaded, or null, in this order: no destination, no consent, a
         * folder with one of the backup's own names in it, then secrets that are missing, kept for another place or a master key of zeros. Secrets
         * that cannot be opened are their own reason: no request was made, so no bucket refused anything. A host asks [cannotStart], which loads the
         * secrets, gives this answer and wipes them.
         */
        internal fun whyNot(to: Destination?, consent: BucketConsent, saved: CloudSecrets.Saved?): CloudWhy? = when {
            to == null -> CloudWhy.WRONG_ENDPOINT
            !consent.allows(to.host, to.bucket) -> CloudWhy.NOT_ALLOWED
            // A folder name an older build let through (the form refuses it now): checked again on load, before anything is sent.
            CloudFormat.prefixClashes(to.prefix) -> CloudWhy.BAD_FOLDER
            // A library that cannot be used reads no saved key: that is not a lost key, and it must never lead to setting up again.
            saved == null && !RustFormat.usable() -> CloudWhy.FORMAT_UNAVAILABLE
            saved == null -> CloudWhy.NO_SECRETS
            // The secrets are for another destination than the one saved (a process death between keeping them and writing the choices, or an older file): never used for this one.
            saved.targetId != to.targetId -> CloudWhy.NO_SECRETS
            // A master key of zeros (a setup an older build left half made) opens nothing and protects nothing: it is as good as no key.
            !CloudRepo.usable(saved.master) -> CloudWhy.NO_SECRETS
            else -> null
        }

        private fun CloudSecrets.Saved.wipe() {
            master.fill(0)
            code.wipe()
        }
    }
}
