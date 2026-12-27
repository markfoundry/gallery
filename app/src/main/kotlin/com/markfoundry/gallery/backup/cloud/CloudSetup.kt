package com.markfoundry.gallery.backup.cloud

import java.io.IOException
import java.security.MessageDigest

/**
 * What the setup form does against a bucket (docs/CLOUD_BACKUP.md section 6): look first, write only after the recovery code was
 * confirmed, make a repository only where the folder holds nothing at all, and never over a `repo.json` or key object that is there.
 */
object CloudSetup {
    sealed interface Probe {
        /** The folder holds nothing: a new repository can be made here. */
        data object New : Probe

        /** `repo.json` is there: the recovery code of that backup is needed ([check] is what it must match). */
        data class Existing(val check: String) : Probe

        /** Only a key object is there: a setup that was cut short. Its own recovery code finishes it ([open] with no check). */
        data object Partial : Probe

        /** Files are there but no `repo.json`, or something that is not ours: nothing is made here (that would split a library in two, or bury one). */
        data object NotEmpty : Probe

        data class Failed(val why: CloudWhy?, val cause: IOException) : Probe
    }

    /** The bucket can be reached with this key (`HEAD`, then a look at the folder); what it holds of ours. Writes nothing. */
    fun probe(s3: S3Client): Probe {
        try {
            s3.headBucket()
            val repo = s3.get("repo.json", limit = 4096)
            if (repo != null) {
                val parsed = CloudRepo.parseRepo(repo) ?: return Probe.NotEmpty
                if (parsed.version > CloudFormat.VERSION) return Probe.Failed(CloudWhy.NEWER_FORMAT, IOException("a newer format"))
                return Probe.Existing(parsed.check)
            }
            val names = s3.list("", maxKeys = 2).objects.map { it.key }
            return when {
                names.isEmpty() -> Probe.New
                names == listOf("k") -> Probe.Partial
                else -> Probe.NotEmpty
            }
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
    }

    /**
     * Looks again (the folder may have changed since the probe), writes the key object, **reads it back and checks that it opens to
     * [master]**, and only then writes `repo.json` (its presence says the repository is complete). A key object that is already there is
     * ours only when [code] opens it (a setup that stopped half way is then finished); anything else is [Created.Occupied].
     */
    fun create(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created {
        // A key of 32 zero bytes is what a wiped one looks like; wrapping it would make a repository nobody can open.
        require(master.size == 32 && master.any { it != 0.toByte() }) { "the master key is empty" }
        try {
            if (!live()) return Created.Cancelled
            if (s3.get("repo.json", limit = 4096) != null) return Created.Occupied
            val names = s3.list("", maxKeys = 2).objects.map { it.key }
            if (names.any { it != "k" }) return Created.Occupied
            // Before each write the setup is asked whether it is still wanted: a page that was left writes nothing more.
            if (names.isEmpty()) {
                if (!live()) return Created.Cancelled
                s3.put("k", CloudRepo.wrapMaster(code, master))
            }
            if (!opensTo(s3, code, master)) return if (names.isEmpty()) Created.Failed(CloudWhy.WRONG_CODE, IOException("the key object does not read back")) else Created.Occupied
            if (!live()) return Created.Cancelled
            s3.put("repo.json", CloudRepo.repoJson(code))
            val back = s3.get("repo.json", limit = 4096)?.let(CloudRepo::parseRepo)
            if (back == null || back.check != CloudRepo.check(code)) return Created.Failed(CloudWhy.WRONG_CODE, IOException("repo.json does not read back"))
            return Created.Done
        } catch (e: IOException) {
            return Created.Failed((CloudErrors.classify(e) as? CloudFailure)?.why, e)
        }
    }

    private fun opensTo(s3: S3Client, code: CloudCode, master: ByteArray): Boolean {
        val obj = s3.get("k", limit = 4096) ?: return false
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
     * A typed [code] for an existing repository: checked against `repo.json`'s check (when [expectedCheck] is given; a half-made one has
     * no `repo.json`), then the key object is opened. Writes nothing. **Opening the key object is the real test**; the check only
     * says "that is not the code" without a request.
     */
    fun open(s3: S3Client, code: CloudCode, expectedCheck: String?): Opened {
        if (expectedCheck != null && CloudRepo.check(code) != expectedCheck) return Opened.WrongCode
        return try {
            val keyObject = s3.get("k", limit = 4096) ?: return Opened.Failed(CloudWhy.WRONG_CODE, IOException("the key object is gone"))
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
