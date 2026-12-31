package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupRunning
import java.io.File

// The writer of deletions over a rig, for this module's tests only. Not in the fixtures on purpose: they ship in a host's debug build, and no build of a
// host may hold a way to the writer before its screens exist.

val CloudRig.removalsFile: File get() = File(dir, "cloud-removals.json")
val CloudRig.removedFile: File get() = File(dir, "cloud-removed.json")

/**
 * The writer over this rig's files, made again (a "restart" reads its queue and records again). [place]: what its files are stamped for. One pair of
 * files whatever the place, which a host's repository never does (it keeps a pair for each place): so a test can hand a writer another place's queue.
 */
fun CloudRig.removals(
    ledger: BackupLedger,
    phoneNow: () -> Long = { nowMs },
    running: BackupRunning = BackupRunning(),
    settled: RemovalSettled = RemovalSettled.None,
    s3: S3Client = s3(),
    place: String = targetId,
): Removals {
    val state = state()
    val stamp = keys.stamp(place)
    return Removals(s3, keys, code, index(s3, state), state, RemovalQueue(removalsFile, keys, stamp), RemovalState(removedFile, stamp), ledger, targetId, server.credentials.keyId, phoneNow, running, settled)
}
