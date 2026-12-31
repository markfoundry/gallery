package com.markfoundry.gallery.backup

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the backup remembers between runs so it can tell the truth later (`files/backup-watch.json`). */
class BackupWatchStateTest {
    @Test
    fun itComesBackAsItWasWritten() {
        val s = BackupWatchState(said = mapOf("TIME_LIMIT" to 5L, "FAILED" to 9L), foregroundLimitAtMs = 77L, lastAutoStartMs = 3L, pendingSinceMs = 4L, lastCopiedAtMs = 6L, libraryFails = 2, errors = 1, errorAtMs = 8L, userStopAtMs = 9L, noProgressAtMs = 10L, cuts = mapOf(41L to 2, 7L to 1), bigFromBytes = 900L, bigAtMs = 11L, autoToldAtMs = 12L, cutAtMs = mapOf(41L to 13L), bigSinceMs = 14L)
        assertEquals(s, BackupWatchState.fromJsonObject(JSONObject(s.toJson())))
    }

    @Test
    fun aMissingOrOddFileIsAnEmptyState() {
        assertEquals(BackupWatchState(), BackupWatchState.fromJsonObject(null))
        assertEquals(BackupWatchState(), BackupWatchState.fromJsonObject(JSONObject("""{"version":1,"said":7,"limitAt":"x"}""")))
    }
}
