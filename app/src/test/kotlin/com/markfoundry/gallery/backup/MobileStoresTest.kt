package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.CloudConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What "Back up new items on mobile data" keeps on the phone: the permission, when it was given, the limit, and the day's count. */
class MobileStoresTest {
    private val set = CloudConfig(host = "h", region = "r", bucket = "b", consentHost = "h", consentBucket = "b")

    @Test
    fun itIsOffByDefaultAndForEveryFileSavedBeforeItExisted() {
        assertFalse(CloudConfig().mobileData)
        assertFalse(CloudConfig().mobileAllowed)
        val old = JSONObject("""{"version":1,"host":"h","region":"r","bucket":"b","chargingOnly":true,"autoBackup":true}""")
        val read = CloudConfig.fromJsonObject(old)
        assertFalse("a saved file without the key reads as off", read.mobileData || read.mobileAllowed)
        assertEquals(0L, read.mobileConsentAtMs)
        assertEquals(0L, read.mobileLimitBytes)
        assertEquals("and its limit as the default", MobileData.DEFAULT_LIMIT, MobileData.limitOrDefault(read.mobileLimitBytes))
    }

    @Test
    fun allowingRecordsTheMomentAndTurningItOffForgetsIt() {
        val on = set.withMobileData(true, 5_000)
        assertTrue(on.mobileData && on.mobileAllowed)
        assertEquals(5_000L, on.mobileConsentAtMs)
        val off = on.withMobileData(false, 9_000)
        assertFalse(off.mobileData || off.mobileAllowed)
        assertEquals("a later on starts from then, not from the first time", 0L, off.mobileConsentAtMs)
        assertEquals(9_000L, off.withMobileData(true, 9_000).mobileConsentAtMs)
    }

    @Test
    fun aSwitchWithNoMomentOnRecordAllowsNothing() {
        assertFalse(CloudConfig(mobileData = true).mobileAllowed)
        assertFalse(CloudConfig.fromJsonObject(JSONObject("""{"version":1,"mobileData":true}""")).mobileAllowed)
        assertFalse(CloudConfig(mobileConsentAtMs = 5).mobileAllowed)
    }

    @Test
    fun itComesBackAsItWasWritten() {
        val on = set.withMobileData(true, 1_800_000_000_000L).copy(mobileLimitBytes = 1_000_000_000)
        assertEquals(on, CloudConfig.fromJsonObject(JSONObject(on.toJson())))
        assertEquals(set, CloudConfig.fromJsonObject(JSONObject(set.toJson())))
    }

    @Test
    fun aNewDestinationAsksAgainAndKeepsTheLimitThatWasChosen() {
        val before = set.withMobileData(true, 5_000).copy(mobileLimitBytes = 100_000_000, autoBackup = false)
        val after = CloudConfig(host = "h2", region = "r", bucket = "b2").withRulesOf(before)
        assertFalse(after.mobileData || after.mobileAllowed)
        assertEquals(0L, after.mobileConsentAtMs)
        assertEquals(100_000_000L, after.mobileLimitBytes)
        assertFalse("the other rules are kept as before", after.autoBackup)
    }

    @Test
    fun theDaysCountComesBackAsItWasWrittenAndAnOldFileHasNone() {
        val s = BackupWatchState(mobileDay = 20_834, mobileBytes = 123_456_789, lastMobileStartMs = 77)
        assertEquals(s, BackupWatchState.fromJsonObject(JSONObject(s.toJson())))
        val old = BackupWatchState.fromJsonObject(JSONObject("""{"version":1,"autoAt":3}"""))
        assertEquals(0L, old.mobileDay)
        assertEquals(0L, old.mobileBytes)
        assertEquals(0L, old.lastMobileStartMs)
        assertEquals("a count below zero is none", 0L, BackupWatchState.fromJsonObject(JSONObject("""{"version":1,"mobileDay":5,"mobileBytes":-9}""")).mobileBytes)
    }

    @Test
    fun theCountIsOnTheFileSoARestartKeepsIt() {
        val file = java.io.File.createTempFile("watch", ".json").also { it.delete() }
        try {
            val direct = java.util.concurrent.Executor { it.run() }
            BackupWatch.storeAt(file, direct).update { MobileData.add(it, 20_834, 250_000_000) }
            val again = BackupWatch.storeAt(file, direct).flow.value
            assertEquals(250_000_000L, MobileData.spent(again, 20_834))
            assertEquals(50_000_000L, MobileData.left(300_000_000, again, 20_834))
        } finally {
            file.delete()
        }
    }
}
