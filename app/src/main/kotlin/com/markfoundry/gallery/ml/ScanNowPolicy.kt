package com.markfoundry.gallery.ml

/**
 * What "Scan now" does with the "Scan now" work that exists already (Live Text and Smart search). Asking again must change
 * nothing while one is queued or running: replacing it started the pass again from nothing each time, and wiped the wait
 * WorkManager had put on a pass that was stopped. The Settings pages and Search asked on every visit.
 */
internal object ScanNowPolicy {
    /** One piece of "Scan now" work as WorkManager has it. [onlyWhileCharging]: the charger is among what it waits for. */
    data class Work(val running: Boolean, val waiting: Boolean, val onlyWhileCharging: Boolean)

    /**
     * A running pass is always kept (the charging choice applies from the next one). A waiting one is kept when it waits for what
     * [onlyWhileCharging] says, and replaced when the choice changed, so that it stops or starts waiting for the charger.
     * With nothing queued or running, the new request simply starts.
     */
    fun existing(work: List<Work>, onlyWhileCharging: Boolean): ExistingWork = when {
        work.any { it.running } -> ExistingWork.KEEP
        work.any { it.waiting && it.onlyWhileCharging == onlyWhileCharging } -> ExistingWork.KEEP
        else -> ExistingWork.REPLACE
    }

    /** True when a waiting "Scan now" waits under the other charging choice: the one case in which a page may queue it again. */
    fun chargingChanged(work: List<Work>, onlyWhileCharging: Boolean): Boolean =
        work.any { it.waiting } && existing(work, onlyWhileCharging) == ExistingWork.REPLACE
}
