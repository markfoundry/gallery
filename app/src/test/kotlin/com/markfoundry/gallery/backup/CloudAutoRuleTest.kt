package com.markfoundry.gallery.backup

import com.markfoundry.gallery.backup.BackupAutoRule.CloudNo
import com.markfoundry.gallery.backup.BackupAutoRule.CloudPhone
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * "Back up automatically while charging on Wi-Fi": when the app starts a cloud backup by itself. The whole table, so that no state of the
 * phone starts one it should not, and none that should start is held back.
 */
class CloudAutoRuleTest {
    private val now = 1_800_000_000_000L
    private val hour = 60 * 60_000L
    private val good = CloudPhone(charging = true, unmetered = true, batterySaver = false, memoryShort = false)

    private fun rule(
        on: Boolean = true,
        setUp: Boolean = true,
        allowed: Boolean = true,
        canRead: Boolean = true,
        phone: CloudPhone = good,
        pending: Int = 5,
        active: Boolean = false,
        restoring: Boolean = false,
        held: Boolean = false,
        last: BackupFinish? = null,
        lastStartMs: Long = 0,
    ) = BackupAutoRule.cloudStart(on, setUp, allowed, canRead, phone, pending, active, restoring, held, last, lastStartMs, now)

    private fun ended(end: BackupEnd, agoMs: Long, copied: Int = 0, failed: Int = 0) = BackupFinish(BackupResult(end, copied, 0, failed, 0, 0), now - agoMs, target = "t")

    @Test
    fun itStartsWhenEverythingHolds() {
        assertNull("null is a start", rule())
    }

    @Test
    fun thePhonesStateDecidesOneRowAtATime() {
        assertEquals(CloudNo.NOT_CHARGING, rule(phone = good.copy(charging = false)))
        assertEquals(CloudNo.METERED, rule(phone = good.copy(unmetered = false)))
        assertEquals(CloudNo.BATTERY_SAVER, rule(phone = good.copy(batterySaver = true)))
        assertEquals(CloudNo.MEMORY, rule(phone = good.copy(memoryShort = true)))
        // Every combination of the four: a start only when all four are right.
        for (c in listOf(true, false)) for (u in listOf(true, false)) for (s in listOf(true, false)) for (m in listOf(true, false)) {
            val no = rule(phone = CloudPhone(charging = c, unmetered = u, batterySaver = s, memoryShort = m))
            assertEquals("charging=$c unmetered=$u saver=$s memoryShort=$m", c && u && !s && !m, no == null)
        }
    }

    @Test
    fun theSwitchTheSetupTheConsentAndThePhotoPermissionComeFirst() {
        assertEquals(CloudNo.OFF, rule(on = false))
        assertEquals(CloudNo.NOT_SET_UP, rule(setUp = false))
        assertEquals(CloudNo.NOT_ALLOWED, rule(allowed = false))
        assertEquals(CloudNo.NO_PHOTO_ACCESS, rule(canRead = false))
        assertEquals("off wins over everything", CloudNo.OFF, rule(on = false, setUp = false, phone = good.copy(charging = false)))
    }

    @Test
    fun nothingNewOrARunGoingOrARestoreOrTheVaultHoldMeansNoStart() {
        assertEquals(CloudNo.NOTHING_NEW, rule(pending = 0))
        // No double run: a manual run, an automatic one, a retry that waits, a transfer job: all are "active".
        assertEquals(CloudNo.ACTIVE, rule(active = true))
        assertEquals(CloudNo.RESTORING, rule(restoring = true))
        assertEquals(CloudNo.VAULT_HOLD, rule(held = true))
    }

    @Test
    fun noStartStorm() {
        assertEquals("a start a minute ago", CloudNo.TOO_SOON, rule(lastStartMs = now - 60_000))
        assertEquals(CloudNo.TOO_SOON, rule(lastStartMs = now - BackupAutoRule.MIN_GAP_MS + 1))
        assertNull(rule(lastStartMs = now - BackupAutoRule.MIN_GAP_MS))
        assertNull("a clock that went back does not hold it for good", rule(lastStartMs = now + hour))
        // A hundred looks in a quarter of an hour (new photos keep arriving): one start.
        var lastStart = 0L
        var starts = 0
        for (i in 0 until 100) {
            val at = now + i * 9_000L
            if (BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, lastStart, at) == null) {
                starts++
                lastStart = at
            }
        }
        assertEquals(1, starts)
    }

    @Test
    fun aStopOfTheUsersHoldsItForADayAndNoLonger() {
        // The Stop's own time, written when it is pressed (CloudAutoLookTest runs it through the code Stop runs): not a saved ending, which a
        // Stop on work that only waited never writes and which a run for a few chosen files writes too.
        assertEquals(CloudNo.WAITS, BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, userStopMs = now - hour))
        assertEquals(CloudNo.WAITS, BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, userStopMs = now - 24 * hour + 1))
        assertNull("a backup the user stopped once is not off for good", BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, userStopMs = now - 24 * hour))
        // A clock that went back a little (the network sets it) does not release the hold; a date that is a day or more off holds nothing.
        assertEquals(CloudNo.WAITS, BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, userStopMs = now + 1))
        assertEquals(CloudNo.WAITS, BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, userStopMs = now + hour))
        assertNull(BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, userStopMs = now + 24 * hour))
        assertNull("a saved Stopped ending alone holds nothing", rule(last = ended(BackupEnd.Stopped, agoMs = hour)))
        assertEquals(CloudNo.WAITS, BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, noProgressMs = now - hour))
        assertNull(BackupAutoRule.cloudStart(true, true, true, true, good, 5, false, false, false, null, 0, now, noProgressMs = now - 6 * hour))
    }

    @Test
    fun anEndingThatWouldOnlyRepeatIsTriedOnceADay() {
        val needUser = listOf(
            BackupEnd.Cloud(CloudWhy.WRONG_KEY), BackupEnd.Cloud(CloudWhy.NO_SECRETS), BackupEnd.Cloud(CloudWhy.FULL), BackupEnd.Cloud(CloudWhy.NO_BUCKET),
            BackupEnd.Cloud(CloudWhy.WRONG_CODE), BackupEnd.Cloud(CloudWhy.NEWER_FORMAT), BackupEnd.PhoneFull,
        )
        for (end in needUser) {
            assertEquals("$end", CloudNo.WAITS, rule(last = ended(end, agoMs = hour)))
            assertNull("$end, a day later (the key or the room may have been put right)", rule(last = ended(end, agoMs = 24 * hour)))
        }
        // Only failures and nothing copied, with nothing new since: the same files would fail again.
        assertEquals(CloudNo.WAITS, rule(pending = 2, last = ended(BackupEnd.Complete, agoMs = hour, copied = 0, failed = 2)))
        assertNull("something new came", rule(pending = 3, last = ended(BackupEnd.Complete, agoMs = hour, copied = 0, failed = 2)))
        assertNull(rule(pending = 2, last = ended(BackupEnd.Complete, agoMs = 24 * hour, copied = 0, failed = 2)))
    }

    @Test
    fun whatPassesByItselfDoesNotHoldIt() {
        for (end in listOf(BackupEnd.Cloud(CloudWhy.NO_CONNECTION), BackupEnd.Cloud(CloudWhy.CLOCK), BackupEnd.Complete, BackupEnd.Held, BackupEnd.NoLibraryAccess)) {
            assertNull("$end", rule(last = ended(end, agoMs = 60_000, copied = 3)))
        }
    }
}
