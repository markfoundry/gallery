package com.markfoundry.gallery.backup

import androidx.work.WorkInfo
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words the log uses for why a backup run paused or ended (docs/CLOUD_BACKUP.md 13.15). */
class BackupWhyTest {
    @Test
    fun everyReasonOfThePhoneHasOneOfTheLogsWords() {
        assertEquals("heat", BackupWhy.of(Reason.THERMAL))
        assertEquals("memory", BackupWhy.of(Reason.LOW_MEMORY))
        for (r in listOf(Reason.BATTERY_SAVER, Reason.LOW_BATTERY, Reason.NOT_CHARGING)) assertEquals(r.name, "battery", BackupWhy.of(r))
        assertEquals("other", BackupWhy.of(Reason.USING_APP))
        // And the pacer's own name stays beside it, so "battery" says which battery rule.
        assertEquals("not_charging", BackupWhy.detail(Reason.NOT_CHARGING))
        assertEquals("battery_saver", BackupWhy.detail(Reason.BATTERY_SAVER))
    }

    @Test
    fun aPauseForMemoryCarriesTheNumbersAndNoOtherPauseAsksForThem() {
        var asked = 0
        val numbers = { asked++; "availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93 systemLow=no" }
        assertEquals("why=memory detail=low_memory availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93 systemLow=no", BackupWhy.pauseText(Reason.LOW_MEMORY, false, memory = numbers))
        assertEquals(1, asked)
        assertEquals("why=heat detail=thermal", BackupWhy.pauseText(Reason.THERMAL, false, memory = numbers))
        assertEquals("why=battery detail=low_battery", BackupWhy.pauseText(Reason.LOW_BATTERY, false, memory = numbers))
        assertEquals("a memory line that has no reading yet is just the reason", "why=memory detail=low_memory", BackupWhy.pauseText(Reason.LOW_MEMORY, false) { null })
        assertEquals(1, asked)
    }

    @Test
    fun withNoReasonFromThePhoneAPauseIsTheVaultHoldOrAStop() {
        assertEquals("why=vault_hold", BackupWhy.pauseText(null, true) { null })
        assertEquals("why=stop", BackupWhy.pauseText(null, false) { null })
        // The Vault hold is what the pacer's own stop test says too: the phone's reason, when there is one, comes first.
        assertEquals("why=heat detail=thermal", BackupWhy.pauseText(Reason.THERMAL, true) { null })
    }

    @Test
    fun aRunEndsForTheReasonTheLogNames() {
        fun why(end: BackupEnd, pause: Reason? = null, stopCode: Int? = null, byUser: Boolean = false) = BackupWhy.ending(end, pause, stopCode, byUser)
        assertEquals("none", why(BackupEnd.Complete))
        assertEquals("vault_hold", why(BackupEnd.Held))
        assertEquals("network_lost", why(BackupEnd.Cloud(CloudWhy.NO_CONNECTION)))
        // A pause for the phone's state, whatever else is true of the stop.
        assertEquals("battery", why(BackupEnd.Stopped, pause = Reason.NOT_CHARGING, byUser = true))
        assertEquals("heat", why(BackupEnd.Stopped, pause = Reason.THERMAL))
        // ... and over what WorkManager says (the phone was already saying leave it alone), which is over a Stop.
        assertEquals("battery", why(BackupEnd.Stopped, pause = Reason.LOW_BATTERY, stopCode = WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals("heat", why(BackupEnd.Stopped, pause = Reason.THERMAL, stopCode = WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY, byUser = true))
        assertEquals("time_limit", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_TIMEOUT, byUser = true))
        assertEquals("network_lost", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY, byUser = true))
        assertEquals("memory", why(BackupEnd.Stopped, pause = Reason.LOW_MEMORY))
        // No pacer reason: what WorkManager says, then the user, then "other".
        assertEquals("stop", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertEquals("stop", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_USER))
        assertEquals("network_lost", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals("battery", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_CONSTRAINT_CHARGING))
        assertEquals("battery", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW))
        assertEquals("time_limit", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals("time_limit", why(BackupEnd.Stopped, stopCode = WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertEquals("stop", why(BackupEnd.Stopped, byUser = true))
        assertEquals("other", why(BackupEnd.Stopped))
        // Ends that are not a stop at all are "other"; the line's own `end=` says which.
        for (end in listOf(BackupEnd.DriveFull, BackupEnd.Unavailable, BackupEnd.NoAccess, BackupEnd.PhoneFull, BackupEnd.ReadOnly, BackupEnd.NoLibraryAccess, BackupEnd.Cloud(CloudWhy.FULL), BackupEnd.Refused(10, 5))) {
            assertEquals(end.toString(), "other", why(end))
        }
    }

    @Test
    fun theSystemsStopReasonIsInWordsAndAnUnknownOneIsSaidSo() {
        assertEquals("timeout", BackupWhy.stopReasonName(WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals("connectivity", BackupWhy.stopReasonName(WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY))
        assertEquals("charging", BackupWhy.stopReasonName(WorkInfo.STOP_REASON_CONSTRAINT_CHARGING))
        assertEquals("quota", BackupWhy.stopReasonName(WorkInfo.STOP_REASON_QUOTA))
        assertEquals("foreground_timeout", BackupWhy.stopReasonName(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertEquals("unknown", BackupWhy.stopReasonName(12345))
        // Every word is one token: it goes into a line of key=value pairs.
        for (code in -600..40) assertTrue("$code", Regex("[a-z_]+").matches(BackupWhy.stopReasonName(code)))
    }

    @Test
    fun androidsTimeLimitsHaveANameAndTheSixHourOneIsToldApart() {
        // The six hours a day Android gives a dataSync foreground service (Android 15), and the ten minutes it gives plain work: both are "time_limit",
        // and `systemStop=` says which.
        assertEquals("time_limit", BackupWhy.ofStop(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertEquals("time_limit", BackupWhy.ofStop(WorkInfo.STOP_REASON_TIMEOUT))
        assertEquals("why=time_limit systemStop=foreground_timeout", BackupWhy.pauseText(null, held = false, systemStop = WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT) { null })
        assertEquals("why=time_limit systemStop=timeout", BackupWhy.pauseText(null, held = false, systemStop = WorkInfo.STOP_REASON_TIMEOUT) { null })
        assertTrue(BackupWhy.isTimeLimit(WorkInfo.STOP_REASON_TIMEOUT))
        assertTrue(BackupWhy.isTimeLimit(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        assertTrue(BackupWhy.isForegroundLimit(WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
        // Only the six-hour one is the day's limit: the ten minutes of plain work end every slice and are told to nobody.
        assertFalse(BackupWhy.isForegroundLimit(WorkInfo.STOP_REASON_TIMEOUT))
        for (code in listOf(null, WorkInfo.STOP_REASON_CANCELLED_BY_APP, WorkInfo.STOP_REASON_USER, WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY, WorkInfo.STOP_REASON_CONSTRAINT_CHARGING, WorkInfo.STOP_REASON_QUOTA)) {
            assertFalse("$code", BackupWhy.isTimeLimit(code))
            assertFalse("$code", BackupWhy.isForegroundLimit(code))
        }
    }
}
