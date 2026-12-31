package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.BucketDoor
import java.io.File

/** Where a backup lives. [targetId] is the ledger's id of it and the input of the stamp: its string must never change. */
data class Destination(val host: String, val bucket: String, val prefix: String, val region: String) {
    val targetId: String get() = BackupTargetIds.cloud(host, bucket, prefix)

    /** No part of the place, so a log line or message that prints a destination names no endpoint, bucket or folder. */
    override fun toString() = "Destination"
}

/**
 * One new door per client, so a cancel closes only that client's connections. Null: not a destination the host may reach. A door sends the Host
 * header `to.host` exactly, with no port added: a share link's addresses are signed for that name ([Repository.reader]).
 */
fun interface BucketDoors {
    fun open(to: Destination, credentials: () -> BucketCredentials): BucketDoor?
}

/** Everything the package needs from the device: folders and ports, never a platform type. */
class Host(
    /** Not in a device backup: the secrets, the index journal, the state, the saved list, the restore queue, the share files ([RepoFiles]). */
    val keep: File,
    /** May be cleared by the system: thumbnails, open originals, saved copies ([RepoFiles]). */
    val cache: File,
    /** Seals the secrets file and the share site. */
    val wrap: SecretWrap,
    val doors: BucketDoors,
    /**
     * The user's consent to the destination. The package reads it when it makes a run, a session or a list ([CloudWhy.NOT_ALLOWED]). Before every
     * request the rule is one per facade: a setup's attempt asks it itself, whatever the door does ([BucketSetup]); what a [Repository] makes leaves
     * it to the door, which must ask it again before every request (`BucketGateway` does; the package cannot see what a second host's door sends).
     */
    val consent: BucketConsent,
    val log: CoreLog = CoreLog.None,
    /**
     * Milliseconds on a clock that only goes forward **and keeps counting while the device sleeps** (on Android `SystemClock.elapsedRealtime`): the bucket's
     * own time is its last `Date` plus the time since on this clock ([BucketClock]). The default stops in sleep on some systems, which makes that time run
     * late, never early: a hold then lasts longer, never shorter.
     */
    val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
)
