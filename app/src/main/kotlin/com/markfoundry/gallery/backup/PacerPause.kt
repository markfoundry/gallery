package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.DeviceState
import com.markfoundry.gallery.perf.MemoryPressure
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.gallery.perf.ScanJob
import com.markfoundry.sealedbucket.backup.PauseKind
import com.markfoundry.sealedbucket.backup.UploadSlots

/** What a pause of the pacer means to the uploads in flight ([PauseKind]). Pure, so the table is a unit test ([PacerPauseTest]). */
internal object PacerPause {
    /**
     * A pause for the battery (battery saver, a low battery, unplugged with "Only while charging") lets the uploads in flight finish. Any other
     * pause ends them: a hot phone or one short of memory is not left with uploads running.
     */
    fun kind(reason: Reason): PauseKind = when (reason) {
        Reason.BATTERY_SAVER, Reason.LOW_BATTERY, Reason.NOT_CHARGING -> PauseKind.LET_UPLOADS_FINISH
        Reason.THERMAL, Reason.LOW_MEMORY, Reason.USING_APP -> PauseKind.END_UPLOADS
    }

    /** The uploads at once while swap is nearly full and nothing is short ([DeviceState.swapSqueezed]). */
    const val UPLOADS_WHILE_SWAP_IS_BUSY = 1

    /**
     * How many uploads may be in flight now: [UPLOADS_WHILE_SWAP_IS_BUSY] while swap alone presses (a phone with RAM Plus lives there; swap never pauses
     * uploads, [com.markfoundry.gallery.perf.MemoryRule.LIGHT]), else as many as the target allows. A real shortage is not decided here: it pauses
     * the run ([kind]).
     */
    fun uploadsAllowed(state: DeviceState): Int = if (state.swapSqueezed) UPLOADS_WHILE_SWAP_IS_BUSY else UploadSlots.MAX

    /**
     * Memory has run short for [job] by the rule it is judged by (the system's flag, under the critical line, a RUNNING_LOW or worse trim; swap never counts
     * for a light job): the one pause the run does not leave until a file ends ([BackupControl.urgentPause]), because a phone short of memory is not
     * left with uploads running for as long as a long video takes.
     */
    fun memoryShort(state: DeviceState, job: ScanJob): Boolean = state.memoryFor(job) == MemoryPressure.CRITICAL
}
