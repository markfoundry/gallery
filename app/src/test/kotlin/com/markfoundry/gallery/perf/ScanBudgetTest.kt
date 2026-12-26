package com.markfoundry.gallery.perf

import com.markfoundry.gallery.backup.BackupMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanBudgetTest {
    private val auto = ScanJob("Smart search", JobPriority.AUTOMATIC, onlyWhileCharging = true)
    private val autoAnyPower = ScanJob("People", JobPriority.AUTOMATIC, onlyWhileCharging = false)
    private val manual = ScanJob("Smart search", JobPriority.MANUAL)
    private val user = ScanJob("Cleanup", JobPriority.USER)

    @Test
    fun aCoolPhoneOnTheChargerRunsEveryJobAtItsOwnBudget() {
        val ok = DeviceState()
        assertEquals(Decision(Verdict.RUN, null, 0.40f), ScanBudget.decide(ok, auto))
        assertEquals(Decision(Verdict.RUN, null, 0.60f), ScanBudget.decide(ok, user))
        assertEquals(Decision(Verdict.RUN, null, 0.80f), ScanBudget.decide(ok, manual))
    }

    @Test
    fun thermalLightSlowsAndModerateOrWorsePausesEveryKindOfJob() {
        for (job in listOf(auto, user, manual)) {
            val light = ScanBudget.decide(DeviceState(thermalStatus = Thermal.LIGHT), job)
            assertEquals(Verdict.SLOW, light.verdict)
            assertEquals(Reason.THERMAL, light.reason)
            assertTrue(light.cores < ScanBudget.cores(job.priority))
            for (status in Thermal.MODERATE..Thermal.SHUTDOWN) {
                val d = ScanBudget.decide(DeviceState(thermalStatus = status), job)
                assertEquals("status $status", Decision(Verdict.PAUSE, Reason.THERMAL, 0f), d)
            }
        }
    }

    @Test
    fun lowMemoryPausesAndSqueezedMemorySlowsEvenAScanTheUserStarted() {
        for (job in listOf(auto, user, manual)) {
            assertEquals(Decision(Verdict.PAUSE, Reason.LOW_MEMORY, 0f), ScanBudget.decide(DeviceState(memory = MemoryPressure.CRITICAL), job))
            val slow = ScanBudget.decide(DeviceState(memory = MemoryPressure.ELEVATED), job)
            assertEquals(Verdict.SLOW, slow.verdict)
            assertEquals(Reason.LOW_MEMORY, slow.reason)
        }
    }

    @Test
    fun batteryRulesApplyOnlyToPassesNobodyIsWatching() {
        val saver = DeviceState(batterySaver = true)
        assertEquals(Decision(Verdict.PAUSE, Reason.BATTERY_SAVER, 0f), ScanBudget.decide(saver, auto))
        assertEquals(Verdict.RUN, ScanBudget.decide(saver, manual).verdict)
        assertEquals(Verdict.RUN, ScanBudget.decide(saver, user).verdict)

        val low = DeviceState(batteryPercent = 19, charging = false)
        assertEquals(Decision(Verdict.PAUSE, Reason.LOW_BATTERY, 0f), ScanBudget.decide(low, autoAnyPower))
        assertEquals(Verdict.RUN, ScanBudget.decide(low, manual).verdict)

        // Plugged in, a low battery is fine; exactly 20% unplugged is fine for a pass that may run on battery.
        assertEquals(Verdict.RUN, ScanBudget.decide(DeviceState(batteryPercent = 5, charging = true), auto).verdict)
        assertEquals(Verdict.RUN, ScanBudget.decide(DeviceState(batteryPercent = 20, charging = false), autoAnyPower).verdict)
    }

    @Test
    fun onlyWhileChargingIsTheUsersSwitchAndNotAnyNewRule() {
        val unplugged = DeviceState(charging = false, batteryPercent = 80)
        assertEquals(Decision(Verdict.PAUSE, Reason.NOT_CHARGING, 0f), ScanBudget.decide(unplugged, auto))
        assertEquals(Verdict.RUN, ScanBudget.decide(unplugged, autoAnyPower).verdict)
        assertEquals(Verdict.RUN, ScanBudget.decide(unplugged, manual).verdict)
    }

    @Test
    fun theReasonShownFollowsTheOrderOfTheRules() {
        val everything = DeviceState(
            thermalStatus = Thermal.SEVERE, memory = MemoryPressure.CRITICAL, batterySaver = true, batteryPercent = 3, charging = false,
        )
        assertEquals(Reason.THERMAL, ScanBudget.decide(everything, auto).reason)
        assertEquals(Reason.LOW_MEMORY, ScanBudget.decide(everything.copy(thermalStatus = Thermal.NONE), auto).reason)
        assertEquals(Reason.BATTERY_SAVER, ScanBudget.decide(everything.copy(thermalStatus = Thermal.NONE, memory = MemoryPressure.NONE), auto).reason)
        assertEquals(Reason.LOW_BATTERY, ScanBudget.decide(everything.copy(thermalStatus = Thermal.NONE, memory = MemoryPressure.NONE, batterySaver = false), auto).reason)
    }

    @Test
    fun aFingerOnTheVisibleAppSlowsAnyScanToATrickle() {
        for (job in listOf(auto, user, manual)) {
            val d = ScanBudget.decide(DeviceState(appVisible = true, userInteracting = true), job)
            assertEquals(Verdict.SLOW, d.verdict)
            assertEquals(Reason.USING_APP, d.reason)
            assertEquals(ScanBudget.TRICKLE_CORES, d.cores, 0f)
        }
        // On screen but untouched, or touched while hidden: no trickle.
        assertEquals(Verdict.RUN, ScanBudget.decide(DeviceState(appVisible = true, userInteracting = false), manual).verdict)
        assertEquals(Verdict.RUN, ScanBudget.decide(DeviceState(appVisible = false, userInteracting = true), manual).verdict)
    }

    @Test
    fun aWarmPhoneBeingUsedKeepsTheSmallestBudgetAndTheWarmReason() {
        val d = ScanBudget.decide(DeviceState(thermalStatus = Thermal.LIGHT, appVisible = true, userInteracting = true), manual)
        assertEquals(Verdict.SLOW, d.verdict)
        assertEquals(Reason.THERMAL, d.reason)
        assertEquals(ScanBudget.TRICKLE_CORES, d.cores, 0f)
    }

    @Test
    fun budgetsNeverRiseWhenSomethingIsWrong() {
        val states = listOf(
            DeviceState(thermalStatus = Thermal.LIGHT), DeviceState(memory = MemoryPressure.ELEVATED),
            DeviceState(appVisible = true, userInteracting = true), DeviceState(thermalStatus = Thermal.MODERATE),
        )
        for (job in listOf(auto, user, manual)) for (s in states) {
            assertTrue(ScanBudget.decide(s, job).cores <= ScanBudget.cores(job.priority))
        }
    }

    @Test
    fun theStatusLineSaysWhatIsHappeningInPlainWords() {
        assertNull(ScanStatusText.line(ScanCondition.Idle))
        assertNull(ScanStatusText.line(ScanCondition.Running))
        assertTrue(ScanStatusText.heldBack(ScanCondition.Waiting("Smart search")))
        assertTrue(ScanStatusText.heldBack(ScanCondition.VaultImport))
        // A pause under a queued Scan now is an automatic pass's, left behind: the work's own constraint lines say why it is queued
        // ("Waits for the charger. Turn off Only while charging"), so no pause reason counts as a retry.
        for (r in Reason.entries) assertFalse("$r", ScanStatusText.heldBack(ScanCondition.Paused(r)))
        assertFalse(ScanStatusText.heldBack(ScanCondition.Running))
        assertFalse(ScanStatusText.heldBack(ScanCondition.Slowed(Reason.THERMAL)))
        assertFalse(ScanStatusText.heldBack(null))
        assertEquals("Paused: phone is warm", ScanStatusText.line(ScanCondition.Paused(Reason.THERMAL)))
        assertEquals("Paused: low memory", ScanStatusText.line(ScanCondition.Paused(Reason.LOW_MEMORY)))
        assertEquals("Paused: battery saver is on", ScanStatusText.line(ScanCondition.Paused(Reason.BATTERY_SAVER)))
        assertEquals("Paused: battery is low", ScanStatusText.line(ScanCondition.Paused(Reason.LOW_BATTERY)))
        assertEquals("Paused: waiting for the charger", ScanStatusText.line(ScanCondition.Paused(Reason.NOT_CHARGING)))
        assertEquals("Slowed: phone is warm", ScanStatusText.line(ScanCondition.Slowed(Reason.THERMAL)))
        assertEquals("Slowed while you use the app", ScanStatusText.line(ScanCondition.Slowed(Reason.USING_APP)))
        assertEquals("Waiting: Smart search is scanning", ScanStatusText.line(ScanCondition.Waiting("Smart search")))
        assertEquals("Finish adding to the Vault first", ScanStatusText.line(ScanCondition.VaultImport))
        assertEquals("the Back up photos page says the same", BackupMessages.VAULT_FIRST, ScanStatusText.VAULT_IMPORT)
        assertEquals(ScanCondition.Paused(Reason.THERMAL), ScanCondition.of(Decision(Verdict.PAUSE, Reason.THERMAL, 0f)))
        assertEquals(ScanCondition.Running, ScanCondition.of(Decision(Verdict.RUN, null, 0.4f)))
    }

    // --- Thermal headroom (PowerManager.getThermalHeadroom): a charging Samsung often sits at MODERATE without being hot ---

    @Test
    fun aChargingPassOnAModerateStatusWithRoomLeftIsSlowedNotStopped() {
        val d = ScanBudget.decide(DeviceState(thermalStatus = Thermal.MODERATE, thermalHeadroom = 0.6f, charging = true), autoAnyPower)
        assertEquals(Verdict.SLOW, d.verdict)
        assertEquals(Reason.THERMAL, d.reason)
        assertEquals(ScanBudget.AUTOMATIC_CORES * ScanBudget.SLOW_SHARE, d.cores, 1e-6f)
    }

    @Test
    fun aModerateStatusStillPausesWhenTheHeadroomIsGoneUnknownOrTheChargerIsOut() {
        fun v(headroom: Float, charging: Boolean) = ScanBudget.decide(DeviceState(thermalStatus = Thermal.MODERATE, thermalHeadroom = headroom, charging = charging), autoAnyPower).verdict
        assertEquals(Verdict.PAUSE, v(0.9f, true))
        assertEquals(Verdict.PAUSE, v(Float.NaN, true))
        assertEquals(Verdict.PAUSE, v(0.6f, false))
    }

    @Test
    fun severeAndWorseAlwaysPauseWhateverTheHeadroom() {
        assertEquals(Verdict.PAUSE, ScanBudget.decide(DeviceState(thermalStatus = Thermal.SEVERE, thermalHeadroom = 0.1f, charging = true), autoAnyPower).verdict)
    }

    @Test
    fun aPhoneNearingItsThermalLimitSlowsEvenBeforeAnyStatusSaysSo() {
        val d = ScanBudget.decide(DeviceState(thermalStatus = Thermal.NONE, thermalHeadroom = 0.95f), autoAnyPower)
        assertEquals(Verdict.SLOW, d.verdict)
        assertEquals(Reason.THERMAL, d.reason)
        assertEquals(Verdict.RUN, ScanBudget.decide(DeviceState(thermalStatus = Thermal.NONE, thermalHeadroom = 0.5f), autoAnyPower).verdict)
        assertEquals(Verdict.RUN, ScanBudget.decide(DeviceState(thermalHeadroom = Float.NaN), autoAnyPower).verdict)
    }

    @Test
    fun thePauseAJobIsInRightNowIsWhatTheBudgetWouldSayAndNothingWhenItWouldRun() {
        val job = ScanJob("Backup", JobPriority.MANUAL, unattended = true)
        assertEquals(ScanCondition.Paused(Reason.BATTERY_SAVER), ScanBudget.pauseNow(DeviceState(batterySaver = true), job))
        assertEquals(ScanCondition.Paused(Reason.LOW_BATTERY), ScanBudget.pauseNow(DeviceState(charging = false, batteryPercent = 12), job))
        assertEquals(ScanCondition.Paused(Reason.THERMAL), ScanBudget.pauseNow(DeviceState(thermalStatus = Thermal.SEVERE), job))
        assertNull("a phone that is fine, and one that is only slowed, is not a pause", ScanBudget.pauseNow(DeviceState(), job))
        assertNull(ScanBudget.pauseNow(DeviceState(thermalStatus = Thermal.LIGHT), job))
        assertNull("a Scan now that is attended ignores the battery", ScanBudget.pauseNow(DeviceState(batterySaver = true), ScanJob("Backup", JobPriority.MANUAL, unattended = false)))
    }
}
