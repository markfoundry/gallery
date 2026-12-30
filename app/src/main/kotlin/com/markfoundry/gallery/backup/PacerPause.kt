package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.PauseKind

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
}
