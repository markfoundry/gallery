package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.KeyedTarget
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.LibraryContents
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import com.markfoundry.gallery.backup.cloud.library.Link
import com.markfoundry.gallery.backup.cloud.library.SegmentCache
import com.markfoundry.gallery.domain.BackupSource
import com.markfoundry.gallery.net.BucketConsent
import com.markfoundry.gallery.net.BucketCredentials
import java.io.File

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

    /** Why nothing can start from what is saved, or null ([whyNot]). No request is made. */
    fun cannotStart(): CloudWhy? {
        val to = destination()
        val saved = load()
        return try {
            whyNot(to, host.consent, saved)
        } finally {
            saved?.wipe()
        }
    }

    /** The stamp the device's records of this key and place carry, or null when nothing could start from what is saved. */
    fun stamp(): String? {
        val to = destination()
        val saved = load() ?: return null
        return try {
            if (whyNot(to, host.consent, saved) != null) {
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
            whyNot(to, host.consent, saved)?.let {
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
            contents = if (options.skipDuplicates) contentsFor(to, saved, keys, stamp, parts.link, stop) else null
            val target = BucketBackupTarget(
                s3, keys, saved.code, CloudIndex(s3, keys, File(host.keep, RepoFiles.JOURNAL), state, stamp = stamp), state,
                parts.thumbnails, parts.isPrivate, CloudDestination(to.host, to.bucket, to.prefix),
                uploads = options.uploads,
                contents = contents,
                log = host.log,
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
        host.doors.open(to, access)?.let { S3Client(it, to.prefix, stop, maxTries = maxTries, log = host.log) }

    companion object {
        /**
         * Why nothing can start from [to], [consent] and the secrets [saved] that were loaded, or null, in this order: no destination, no consent, a
         * folder with one of the backup's own names in it, then secrets that are missing, kept for another place or a master key of zeros. Secrets
         * that cannot be opened are their own reason: no request was made, so no bucket refused anything. Transitional: public only while the app's
         * screens' session and caches still load the secrets themselves, and internal with [CloudSecrets] in stage F. A host must not load the
         * secrets itself: [cannotStart] gives the same answer and wipes them.
         */
        fun whyNot(to: Destination?, consent: BucketConsent, saved: CloudSecrets.Saved?): CloudWhy? = when {
            to == null -> CloudWhy.WRONG_ENDPOINT
            !consent.allows(to.host, to.bucket) -> CloudWhy.NOT_ALLOWED
            // A folder name an older build let through (the form refuses it now): checked again on load, before anything is sent.
            CloudFormat.prefixClashes(to.prefix) -> CloudWhy.BAD_FOLDER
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
