package com.markfoundry.gallery.freeup

import com.markfoundry.sealedbucket.backup.BackupLedger

/**
 * "Back up again" (design 1.3): a copy that is missing or does not match the photo (one made without location access is one) is
 * forgotten by the ledger, one row each, so the next backup copies the photo again beside the old copy, never over it. Nothing else
 * of the ledger changes; the records stay as they are until the next check.
 */
object BackUpAgain {
    /** The items of [records] at [destination] whose copy is missing or different; their ledger rows are forgotten. Their count. */
    fun forget(ledger: BackupLedger, records: List<FreeUpRecord>, destination: FreeUpDestination): Int {
        val bad = records.filter { it.state == FreeUpState.NO_MATCH && it.why?.backUpAgain == true && it.target == destination.target && it.stamp == destination.stamp }
        bad.forEach { ledger.forget(destination.target, it.key) }
        return bad.size
    }
}
