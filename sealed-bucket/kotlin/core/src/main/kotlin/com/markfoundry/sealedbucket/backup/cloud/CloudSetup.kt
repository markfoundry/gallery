package com.markfoundry.sealedbucket.backup.cloud

import java.io.IOException
import java.security.MessageDigest

/**
 * What the setup form does against a bucket (spec/FORMAT.md section 6): look first, write only after the recovery code was
 * confirmed, make a repository only where the folder holds nothing at all, and never over a `repo.json` or key object that is there.
 * A host calls the steps through [SetupAttempt]; the results here are its answers.
 */
object CloudSetup {
    sealed interface Probe {
        /** The folder holds nothing: a new repository can be made here. */
        data object New : Probe

        /** `repo.json` is there: the recovery code of that backup is needed ([check] is what it must match). */
        data class Existing(val check: String) : Probe

        /** A key object is there and no usable `repo.json`: a setup that was cut short, or a marker that was deleted, hidden or damaged. Its own recovery code finishes it ([open], then [writeMarker]). */
        data object Partial : Probe

        /** Files are there but no `repo.json`, or something that is not ours: nothing is made here (that would split a library in two, or bury one). */
        data object NotEmpty : Probe

        data class Failed(val why: CloudWhy?, val cause: IOException) : Probe
    }

    /** The bucket can be reached with this key (a listing of the folder, then `repo.json`); what it holds of ours. Writes nothing. */
    @SealedBucketInternal
    fun probe(s3: S3Client): Probe {
        try {
            val first = names(s3)
            val repo = s3.getMarker()
            val parsed = repo?.let(CloudRepo::parseRepo)
            // A version above ours is a newer format whatever else the file holds.
            if (repo != null && CloudRepo.isNewer(repo)) return Probe.Failed(CloudWhy.NEWER_FORMAT, IOException("a newer format"))
            parsed?.check?.let { return Probe.Existing(it) }
            if (repo == null && first.isEmpty()) return Probe.New
            // No usable marker (it is missing, hidden or damaged) next to a key object: a repository whose marker is to be written again, once its code opens the key object.
            // Anything else is a folder that holds files of someone's, and nothing is made there.
            return if (s3.getKeyObject() != null) Probe.Partial else Probe.NotEmpty
        } catch (e: IOException) {
            return Probe.Failed((CloudErrors.classify(e) as? CloudFailure)?.why, e)
        }
    }

    sealed interface Created {
        data object Done : Created
        data class Failed(val why: CloudWhy?, val cause: IOException) : Created

        /** `repo.json`, or a key object we cannot open, or other files are there: nothing was written. */
        data object Occupied : Created

        /** The setup was left while it ran: nothing is written after that. */
        data object Cancelled : Created

        /** The key given is 32 zero bytes (wiped, or the key of a repository an older build left half made): nothing is read or written with it. */
        data object EmptyKey : Created
    }

    /**
     * Looks again (the folder may have changed since the probe), writes the key object, **reads it back and checks that it opens to
     * [master]**, and only then writes `repo.json` (its presence says the repository is complete). A key object that is already there is
     * ours only when [code] opens it (a setup that stopped half way is then finished); anything else is [Created.Occupied], **except a repository that is
     * this one already** (a marker for [code] and a key object that opens to [master]: a setup whose keep on the phone failed is confirmed again), which is [Created.Done].
     */
    @SealedBucketInternal
    fun create(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created {
        // A key of 32 zero bytes is what a wiped one looks like; wrapping it would make a repository whose files anyone can open.
        if (!CloudRepo.usable(master)) return Created.EmptyKey
        try {
            s3.getMarker()?.let { marker ->
                if (CloudRepo.isNewer(marker)) return Created.Failed(CloudWhy.NEWER_FORMAT, IOException("a newer format"))
                // This very repository, made a moment ago by a setup whose last step on the phone failed (no room, a Keystore that failed): the marker is for this code and
                // the key object opens to this key, so there is nothing to make and nothing to refuse.
                return if (CloudRepo.parseRepo(marker)?.isFor(code) == true && opensTo(s3, code, master)) Created.Done else Created.Occupied
            }
            val names = names(s3)
            if (names.any { it != "k" }) return Created.Occupied
            // Before each write the setup is asked whether it is still wanted: a page that was left writes nothing more.
            if (names.isEmpty()) {
                if (!live()) return Created.Cancelled
                s3.put("k", CloudRepo.wrapMaster(code, master))
            }
            if (!opensTo(s3, code, master)) return if (names.isEmpty()) Created.Failed(CloudWhy.WRONG_CODE, IOException("the key object does not read back")) else Created.Occupied
            return putMarker(s3, code, live)
        } catch (e: IOException) {
            return Created.Failed((CloudErrors.classify(e) as? CloudFailure)?.why, e)
        }
    }

    /**
     * Writes **only `repo.json`** for a repository whose key object [code] has just opened (to [master]): a setup that was cut short, or a marker that was
     * deleted, hidden or damaged (what [Probe.Partial] says). Nothing else in the folder is looked at or touched, and a marker that is good by now is left.
     */
    @SealedBucketInternal
    fun writeMarker(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created {
        if (!CloudRepo.usable(master)) return Created.EmptyKey
        try {
            val marker = s3.getMarker()
            if (marker != null && CloudRepo.isNewer(marker)) return Created.Failed(CloudWhy.NEWER_FORMAT, IOException("a newer format"))
            if (marker?.let(CloudRepo::parseRepo)?.isFor(code) == true) return Created.Done
            // Never a lower version than the bucket said: the index is read before the marker is written.
            val keys = CloudKeys(master)
            val raises = try {
                CloudIndex(s3, keys, null).read().raisesMarker
            } finally {
                keys.wipe()
            }
            // The read took a while: a marker another device wrote meanwhile is looked at as it is now, and never written over.
            val now = s3.getMarker()
            if (!java.util.Arrays.equals(marker, now)) {
                if (now != null && CloudRepo.isNewer(now)) return Created.Failed(CloudWhy.NEWER_FORMAT, IOException("a newer format"))
                return if (now?.let(CloudRepo::parseRepo)?.isFor(code) == true) Created.Done else Created.Failed(null, IOException("repo.json changed while the list was read"))
            }
            return putMarker(s3, code, live, CloudRepo.repairVersion(marker, raises))
        } catch (e: IOException) {
            return Created.Failed((CloudErrors.classify(e) as? CloudFailure)?.why, e)
        }
    }

    /**
     * The first names in the folder that are the user's or ours: **a folder made in a provider's own web page is not a file**. Backblaze fills a new
     * folder with a zero-length `.bzEmpty`, and the S3 and R2 consoles make an object whose key is the folder's own name (it lists as an empty name);
     * a `.bzEmpty` that holds bytes is somebody's file and counts. At most two are of interest, three are asked for so that a placeholder does not hide one.
     */
    private fun names(s3: S3Client): List<String> = s3.list("", maxKeys = 3).objects.filterNot { it.key.isEmpty() || (it.key == ".bzEmpty" && it.size == 0L) }.map { it.key }

    /** `repo.json`, written (asking [live] first) and read back. */
    private fun putMarker(s3: S3Client, code: CloudCode, live: () -> Boolean, version: Int = CloudFormat.VERSION): Created {
        if (!live()) return Created.Cancelled
        s3.put("repo.json", CloudRepo.repoJson(code, version, s3.clock.nowMs()))
        val back = s3.getMarker()?.let(CloudRepo::parseRepo)
        if (back?.isFor(code) != true) return Created.Failed(CloudWhy.WRONG_CODE, IOException("repo.json does not read back"))
        return Created.Done
    }

    private fun opensTo(s3: S3Client, code: CloudCode, master: ByteArray): Boolean {
        val obj = s3.getKeyObject() ?: return false
        val opened = try {
            CloudRepo.unwrapMaster(code, obj)
        } catch (_: CloudCryptoException) {
            return false
        }
        return MessageDigest.isEqual(opened, master).also { opened.fill(0) }
    }

    sealed interface Opened {
        class Ok(val master: ByteArray) : Opened
        data object WrongCode : Opened
        data class Failed(val why: CloudWhy?, val cause: IOException) : Opened
    }

    /**
     * A typed [code] for an existing repository: the key object is opened with it. Writes nothing. **Opening the key object is the only test**:
     * `repo.json`'s check is not consulted (a changed or damaged one must not lock the owner out of a backup the code opens).
     */
    @SealedBucketInternal
    fun open(s3: S3Client, code: CloudCode): Opened {
        return try {
            val keyObject = s3.getKeyObject() ?: return Opened.Failed(CloudWhy.WRONG_CODE, IOException("the key object is gone"))
            try {
                Opened.Ok(CloudRepo.unwrapMaster(code, keyObject))
            } catch (_: CloudCryptoException) {
                Opened.WrongCode
            }
        } catch (e: IOException) {
            Opened.Failed((CloudErrors.classify(e) as? CloudFailure)?.why, e)
        }
    }
}
