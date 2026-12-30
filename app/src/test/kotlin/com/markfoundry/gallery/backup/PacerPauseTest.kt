package com.markfoundry.gallery.backup

import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.PauseKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which pauses of the pacer let the uploads in flight finish ([PacerPause]): the battery's, and no other. */
class PacerPauseTest {
    private val table = mapOf(
        Reason.BATTERY_SAVER to PauseKind.LET_UPLOADS_FINISH,
        Reason.LOW_BATTERY to PauseKind.LET_UPLOADS_FINISH,
        Reason.NOT_CHARGING to PauseKind.LET_UPLOADS_FINISH,
        Reason.THERMAL to PauseKind.END_UPLOADS,
        Reason.LOW_MEMORY to PauseKind.END_UPLOADS,
        Reason.USING_APP to PauseKind.END_UPLOADS,
    )

    @Test
    fun onlyTheBatterysReasonsLetTheUploadsInFlightFinish() {
        assertEquals("every reason of the pacer is decided here", Reason.entries.toSet(), table.keys)
        for (reason in Reason.entries) assertEquals("$reason", table.getValue(reason), PacerPause.kind(reason))
    }
}
