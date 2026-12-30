package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.RustFormat
import com.markfoundry.sealedbucket.net.BucketCall
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketDoor
import com.markfoundry.sealedbucket.net.HttpResponse
import com.markfoundry.sealedbucket.net.NetError
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Sets up a bucket and its key for a host (docs/CLOUD_BACKUP.md section 6): a client of its own for each attempt, the recovery code and the
 * master key held as [SetupKeys] (never as bytes the host can read), and the secrets kept under [Host.keep]. The words, the order of the steps
 * and the commit stay the host's. Every call blocks: off the main thread.
 */
class BucketSetup internal constructor(
    private val host: Host,
    private val load: () -> CloudSecrets.Saved?,
    private val made: (SetupKeys) -> Unit,
) {
    constructor(host: Host) : this(host, CloudSecrets(File(host.keep, RepoFiles.SECRETS), host.wrap)::load, {})

    /** Whether the format layer can be used in this process: a setup without it makes nothing and says so. Its first call loads the library. */
    fun formatUsable(): Boolean {
        val why = RustFormat.unusable() ?: return true
        host.log.w("BucketSetup", "formatUsable: the format layer cannot be used, $why")
        return false
    }

    /**
     * A client of [to] for one attempt, over a new door of its own, so [SetupAttempt.cancel] closes only its connections. Its requests go to
     * exactly [to]'s host and bucket, and each one asks [Host.consent] first: a setup's host passes the consent the user gave for this place.
     * Null when the host may not reach [to] ([CloudWhy.WRONG_ENDPOINT]). No request is made yet.
     */
    fun attempt(to: Destination, credentials: BucketCredentials, stop: () -> Boolean): SetupAttempt? {
        val door = host.doors.open(to) { credentials } ?: return null
        if (door.host != to.host || door.bucket != to.bucket) {
            door.cancel()
            return null
        }
        val s3 = S3Client(OnlyAsked(door, host.consent), to.prefix, stop, maxTries = SetupAttempt.TRIES, log = host.log)
        return SetupAttempt(to, credentials, s3, CloudSecrets(File(host.keep, RepoFiles.SECRETS), host.wrap), load, made)
    }
}

/** A door that asks [consent] for its own host and bucket before every request, whatever the host's door asks itself. */
private class OnlyAsked(private val door: BucketDoor, private val consent: BucketConsent) : BucketDoor by door {
    override fun send(call: BucketCall): HttpResponse {
        if (!consent.allows(door.host, door.bucket)) throw NetError.ConsentRequired("bucket")
        return door.send(call)
    }
}

/**
 * One setup of [destination] in progress: its client and the user's key for it, in memory only. It keeps no recovery code and no master key:
 * those are the [SetupKeys] its caller holds and discards. A step works on the keys as they are, so a caller whose keys can be discarded on another
 * thread gives each step a [SetupKeys.copy] of its own.
 */
class SetupAttempt internal constructor(
    val destination: Destination,
    private val credentials: BucketCredentials,
    private val s3: S3Client,
    private val secrets: CloudSecrets,
    private val load: () -> CloudSecrets.Saved?,
    private val made: (SetupKeys) -> Unit,
) {
    /** Closes this attempt's connections and refuses its next requests: a request that waits for a slow bucket ends at once. */
    fun cancel() = s3.cancel()

    /** What the folder holds of ours ([CloudSetup.Probe]). Writes nothing. */
    fun probe(): CloudSetup.Probe = CloudSetup.probe(s3)

    /** A new recovery code and master key, for a repository made here ([create]). */
    fun newKeys(): SetupKeys {
        val code = CloudCode.generate()
        val master = try {
            CloudRepo.newMaster()
        } catch (t: Throwable) {
            code.wipe()
            throw t
        }
        return SetupKeys(code, master, made)
    }

    /** Makes the repository with [keys] ([CloudSetup.create]): [live] is asked before each write. */
    fun create(keys: SetupKeys, live: () -> Boolean = { true }): CloudSetup.Created = CloudSetup.create(s3, keys.code, keys.master, live)

    /** Opens the key object with a typed [code] ([CloudSetup.open]). The keys of [Opened.Ok] hold a copy of [code]: the caller wipes its own. */
    fun open(code: CloudCode): Opened = when (val opened = CloudSetup.open(s3, code)) {
        is CloudSetup.Opened.Ok -> {
            val own = try {
                code.copy()
            } catch (t: Throwable) {
                opened.master.fill(0)
                throw t
            }
            Opened.Ok(SetupKeys(own, opened.master, made))
        }
        CloudSetup.Opened.WrongCode -> Opened.WrongCode
        is CloudSetup.Opened.Failed -> Opened.Failed(opened.why, opened.cause)
    }

    /** Writes only `repo.json` for keys [open] gave ([CloudSetup.writeMarker]): [live] is asked before the write. */
    fun writeMarker(keys: SetupKeys, live: () -> Boolean = { true }): CloudSetup.Created = CloudSetup.writeMarker(s3, keys.code, keys.master, live)

    /**
     * What this device holds now against [keys]: the records of another key belong to another repository, those of the same key at another place to
     * that place. A saved file that names no place (an earlier build) counts as this place: the records are stamped for their own. Wipes what it loaded.
     */
    fun heldBefore(keys: SetupKeys): Held {
        val stored = load() ?: return Held.NONE
        try {
            if (!MessageDigest.isEqual(stored.master, keys.master)) return Held.OTHER_KEY
            return if (stored.targetId.isEmpty() || stored.targetId == destination.targetId) Held.SAME_KEY_SAME_PLACE else Held.SAME_KEY_OTHER_PLACE
        } finally {
            stored.master.fill(0)
            stored.code.wipe()
        }
    }

    /**
     * Keeps the key id, the application key, [keys] and the place in the secrets file, over what was there. Throws [IOException] (a full device, a
     * failed seal, or keys that cannot protect anything: discarded ones are never written over the saved key).
     */
    @Throws(IOException::class)
    fun keep(keys: SetupKeys) {
        if (!keys.usable) throw IOException("the keys are empty")
        secrets.save(credentials.keyId, credentials.secret, keys.code, keys.master, destination.targetId)
    }

    sealed interface Opened {
        class Ok(val keys: SetupKeys) : Opened

        data object WrongCode : Opened

        class Failed(val why: CloudWhy?, val cause: IOException) : Opened
    }

    /** What the device holds before a keep: [NONE] and [OTHER_KEY] make the ledger's rows untrue; anything but [SAME_KEY_SAME_PLACE] the local records. */
    enum class Held { NONE, OTHER_KEY, SAME_KEY_OTHER_PLACE, SAME_KEY_SAME_PLACE }

    internal companion object {
        /** Tries per request, as a run's client has. */
        const val TRIES = 5
    }
}

/**
 * A recovery code and its master key, held for one setup. The master key is never readable from outside the package. [copy] gives a step keys of
 * its own, taken under the lock [discard] takes; [discard] zeroes both, and after it [copy] gives null.
 */
class SetupKeys internal constructor(val code: CloudCode, internal val master: ByteArray, private val made: (SetupKeys) -> Unit = {}) {
    private val lock = Any()
    private var discarded = false

    /** Whether the master key can protect anything: 32 bytes, not all zero (a wiped key, or one an older build left). */
    val usable: Boolean get() = synchronized(lock) { CloudRepo.usable(master) }

    fun copy(): SetupKeys? = synchronized(lock) { if (discarded) null else SetupKeys(code.copy(), master.copyOf(), made) }

    fun discard() = synchronized(lock) {
        discarded = true
        master.fill(0)
        code.wipe()
    }

    override fun toString(): String = "SetupKeys(hidden)"

    init {
        made(this)
    }
}
