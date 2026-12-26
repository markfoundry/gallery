package com.markfoundry.gallery.icon

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import com.markfoundry.gallery.icon.AppIconSwitcher.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconSwitcherTest {
    /** The package manager as the switcher sees it: both entries' state, every call written down, and an optional refusal. */
    private class Fake(dark: Boolean, light: Boolean, private val refuse: Pair<Launcher, Boolean>? = null, private val refuseReads: Boolean = false) : LauncherComponents {
        val state = mutableMapOf(Launcher.DARK to dark, Launcher.LIGHT to light)
        val calls = mutableListOf<String>()
        val onCounts = mutableListOf<Int>()

        override fun isEnabled(launcher: Launcher): Boolean {
            calls += "read $launcher"
            if (refuseReads) throw IllegalArgumentException("unknown component")
            return state.getValue(launcher)
        }

        override fun setEnabled(launcher: Launcher, enabled: Boolean) {
            calls += "set $launcher $enabled"
            if (refuse == launcher to enabled) throw SecurityException("refused")
            state[launcher] = enabled
            onCounts += state.values.count { it }
        }
    }

    /** The sync as it ran before the grace: executor and timer both run at once. */
    private fun immediate() = IconSync({ it.run() }) { _, task -> task.run() }

    private fun sets(f: Fake) = f.calls.filter { it.startsWith("set") }

    @Test
    fun theTargetIsEnabledFirstAndTheOtherDisabledAfterIt() {
        val f = Fake(dark = true, light = false)
        assertEquals(Outcome.SWITCHED, AppIconSwitcher(f).apply(Launcher.LIGHT))
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
        assertEquals(mapOf(Launcher.DARK to false, Launcher.LIGHT to true), f.state)
        val back = Fake(dark = false, light = true)
        assertEquals(Outcome.SWITCHED, AppIconSwitcher(back).apply(Launcher.DARK))
        assertEquals(listOf("set DARK true", "set LIGHT false"), sets(back))
    }

    @Test
    fun aStateThatAlreadyMatchesMakesNoChange() {
        for (target in Launcher.entries) {
            val f = Fake(dark = target == Launcher.DARK, light = target == Launcher.LIGHT)
            assertEquals(Outcome.UNCHANGED, AppIconSwitcher(f).apply(target))
            assertEquals(emptyList<String>(), sets(f))
        }
    }

    @Test
    fun theAppIsNeverWithoutALauncherEntryWhateverItStartedFrom() {
        for (dark in listOf(true, false)) for (light in listOf(true, false)) for (target in Launcher.entries) {
            val f = Fake(dark, light)
            AppIconSwitcher(f).apply(target)
            assertTrue("start $dark/$light target $target: counts ${f.onCounts}", f.onCounts.all { it >= 1 })
            // Exactly the target in the end, and no call that was not needed.
            assertEquals(1, f.state.values.count { it })
            assertTrue(f.state.getValue(target))
        }
    }

    @Test
    fun bothOffEnablesTheTargetOnly() {
        val f = Fake(dark = false, light = false)
        assertEquals(Outcome.SWITCHED, AppIconSwitcher(f).apply(Launcher.LIGHT))
        assertEquals(listOf("set LIGHT true"), sets(f))
    }

    @Test
    fun bothOnDisablesTheOtherOnly() {
        val f = Fake(dark = true, light = true)
        assertEquals(Outcome.SWITCHED, AppIconSwitcher(f).apply(Launcher.DARK))
        assertEquals(listOf("set LIGHT false"), sets(f))
    }

    @Test
    fun aRefusedEnableLeavesTheOtherEntryOn() {
        val f = Fake(dark = true, light = false, refuse = Launcher.LIGHT to true)
        assertEquals(Outcome.FAILED, AppIconSwitcher(f).apply(Launcher.LIGHT))
        assertEquals(listOf("set LIGHT true"), sets(f))
        assertTrue(f.state.getValue(Launcher.DARK))
    }

    @Test
    fun aRefusedDisableNeverThrows() {
        val f = Fake(dark = true, light = false, refuse = Launcher.DARK to false)
        assertEquals(Outcome.FAILED, AppIconSwitcher(f).apply(Launcher.LIGHT))
        // Both stay on: two entries is the harmless way to fail (the home screen shows two icons until the next try).
        assertEquals(mapOf(Launcher.DARK to true, Launcher.LIGHT to true), f.state)
    }

    @Test
    fun anUnreadableStateNeverThrowsAndChangesNothing() {
        val f = Fake(dark = true, light = false, refuseReads = true)
        assertEquals(Outcome.FAILED, AppIconSwitcher(f).apply(Launcher.LIGHT))
        assertEquals(emptyList<String>(), sets(f))
    }

    @Test
    fun aComponentNeverSwitchedReadsAsItsManifestDefault() {
        val default = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        assertTrue(PackageLauncherComponents.enabledFrom(default, enabledInManifest = true))
        assertTrue(!PackageLauncherComponents.enabledFrom(default, enabledInManifest = false))
        // Written values win over the manifest.
        assertTrue(PackageLauncherComponents.enabledFrom(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, enabledInManifest = false))
        for (off in listOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED)) {
            assertTrue(!PackageLauncherComponents.enabledFrom(off, enabledInManifest = true))
        }
    }

    @Test
    fun theAppLeavingTheScreenAgainAsksThePackageManagerNothingMore() {
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val sync = immediate()
        sync.request(Launcher.DARK, f)
        val afterFirst = f.calls.size
        assertTrue("the first request reads the state", afterFirst > 0)
        repeat(5) { sync.request(Launcher.DARK, f) }
        assertEquals("nothing is read or written again", afterFirst, f.calls.size)
        sync.request(Launcher.LIGHT, f)
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
        val afterSwitch = f.calls.size
        repeat(3) { sync.request(Launcher.LIGHT, f) }
        assertEquals(afterSwitch, f.calls.size)
        // And back: a changed wish is acted on even though an earlier one was remembered.
        sync.request(Launcher.DARK, f)
        assertEquals(mapOf(Launcher.DARK to true, Launcher.LIGHT to false), f.state)
    }

    @Test
    fun aFailedSwitchIsTriedAgainAtTheNextStop() {
        val f = Fake(dark = true, light = false, refuse = Launcher.LIGHT to true)
        val sync = immediate()
        sync.request(Launcher.LIGHT, f)
        sync.request(Launcher.LIGHT, f)
        assertEquals("both requests tried", listOf("set LIGHT true", "set LIGHT true"), sets(f))
    }

    @Test
    fun requestsQueuedBehindEachOtherRunInOrderAndSeeWhatTheEarlierOneDid() {
        val queue = ArrayDeque<Runnable>()
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val sync = IconSync({ queue.addLast(it) }) { _, task -> queue.addLast(task) }
        sync.request(Launcher.DARK, f)
        sync.request(Launcher.LIGHT, f)
        sync.request(Launcher.DARK, f)
        assertEquals("nothing happens on the caller's thread", emptyList<String>(), f.calls)
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertEquals(listOf("set LIGHT true", "set DARK false", "set DARK true", "set LIGHT false"), sets(f))
        assertEquals(mapOf(Launcher.DARK to true, Launcher.LIGHT to false), f.state)
    }

    @Test
    fun aFreshInstallOnTheDefaultChoiceMakesNoPackageManagerWrite() {
        // What the manifest says before anything is written: Dark on, Light off. The default choice targets Dark.
        val fresh = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        assertEquals(Outcome.UNCHANGED, AppIconSwitcher(fresh).apply(AppIconPolicy.target(com.markfoundry.gallery.settings.AppSettings().appIcon, systemIsDark = false)))
        assertEquals(emptyList<String>(), sets(fresh))
    }

    // --- the decision at a stop ------------------------------------------------------------------------------------------------

    private fun neverBuilt(): LauncherComponents = throw AssertionError("the package manager was touched")

    @Test
    fun aPhoneAlreadyOnTheTargetReadsNothingFromTheSystemAtAStop() {
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val sync = immediate()
        val first = AppIconPolicyTest.Stop()
        assertTrue("the first stop of the process asks, and settles on Dark", sync.onStop(Launcher.DARK, first, { f }) { true })
        assertTrue(first.reads.isNotEmpty())
        val callsAfterFirst = f.calls.size
        repeat(5) {
            val stop = AppIconPolicyTest.Stop()
            assertFalse(sync.onStop(Launcher.DARK, stop, { neverBuilt() }) { true })
            assertEquals("no fact is read, so no system call is made", emptyList<String>(), stop.reads)
        }
        assertEquals(callsAfterFirst, f.calls.size)
    }

    @Test
    fun aStopThePolicyRefusesSwitchesNothingAndSettlesNothing() {
        val f = Fake(dark = true, light = false)
        val sync = immediate()
        for (stop in listOf(AppIconPolicyTest.Stop(held = true), AppIconPolicyTest.Stop(handedOff = true), AppIconPolicyTest.Stop(top = false), AppIconPolicyTest.Stop(interactive = false), AppIconPolicyTest.Stop(inCall = true), AppIconPolicyTest.Stop(changing = true))) {
            assertFalse(sync.onStop(Launcher.LIGHT, stop, { neverBuilt() }) { true })
        }
        assertEquals(emptyList<String>(), f.calls)
        // Still pending: the next stop that is a real leave switches.
        assertTrue(sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true })
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    @Test
    fun aChangedWishIsAskedAboutEvenAfterTheOldOneSettled() {
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val sync = immediate()
        assertTrue(sync.onStop(Launcher.DARK, AppIconPolicyTest.Stop(), { f }) { true })
        val stop = AppIconPolicyTest.Stop()
        assertTrue(sync.onStop(Launcher.LIGHT, stop, { f }) { true })
        assertTrue(stop.reads.isNotEmpty())
        assertEquals(mapOf(Launcher.DARK to false, Launcher.LIGHT to true), f.state)
    }

    @Test
    fun aFailedSwitchIsNotSettledSoTheNextStopAsksAgain() {
        val f = Fake(dark = true, light = false, refuse = Launcher.LIGHT to true)
        val sync = immediate()
        assertTrue(sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true })
        val again = AppIconPolicyTest.Stop()
        assertTrue(sync.onStop(Launcher.LIGHT, again, { f }) { true })
        assertTrue(again.reads.isNotEmpty())
    }

    // --- the grace period ------------------------------------------------------------------------------------------------------

    /** A sync whose timer is held by the test: what was scheduled, and when the test lets it run. */
    private class Timed {
        val timers = mutableListOf<Pair<Long, Runnable>>()
        val sync = IconSync({ it.run() }) { delay, task -> timers += delay to task }
        fun fire(index: Int = timers.lastIndex) = timers[index].second.run()
    }

    @Test
    fun aStopThatPassesOnlySchedulesTheSwitchAndWritesNothingYet() {
        // Seen on Android 15: the task is removed about a second AFTER the write. Writing at the stop threw out anyone who came straight back.
        val f = Fake(dark = true, light = false)
        val timed = Timed()
        assertTrue(timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true })
        assertEquals(1, timed.timers.size)
        assertEquals(AppIconSwitcher.GRACE_MS, timed.timers.single().first)
        assertEquals("nothing is written during the grace", emptyList<String>(), f.calls)
        timed.fire()
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    @Test
    fun theGraceIsLongerThanTheLagBetweenTheWriteAndTheTaskRemoval() {
        // The emulator showed 1.0 s from the write to `wm_finish_activity ... disabled-package`; the grace is at least two and a half times that.
        assertTrue(AppIconSwitcher.GRACE_MS >= 2_500L)
        assertTrue("short enough to feel like part of leaving the app", AppIconSwitcher.GRACE_MS <= 10_000L)
    }

    @Test
    fun comingBackBeforeTheGraceEndsCancelsTheSwitch() {
        val f = Fake(dark = true, light = false)
        val timed = Timed()
        timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true }
        timed.sync.cancelPending() // any activity of the app starting
        timed.fire()
        assertEquals(emptyList<String>(), f.calls)
        // The switch is still wanted: the next real leave schedules it again and it goes through.
        assertTrue(timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true })
        timed.fire()
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    @Test
    fun anyActivityOfTheAppStartingCancelsTheSwitchAndNothingElseDoes() {
        // The app-wide callback is wired to the same cancel as MainActivity's old onStart: another activity of the app (a photo opened
        // from another app lands in the gallery's task) starting is enough, whichever activity it is.
        val f = Fake(dark = true, light = false)
        val timed = Timed()
        val callbacks = DropPendingSwitchOnStart(timed.sync::cancelPending)
        val other = Activity()
        timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true }
        // The rest of the lifecycle (including this activity's own stop) leaves it pending.
        callbacks.onActivityCreated(other, null)
        callbacks.onActivityResumed(other)
        callbacks.onActivityPaused(other)
        callbacks.onActivityStopped(other)
        callbacks.onActivitySaveInstanceState(other, Bundle())
        callbacks.onActivityDestroyed(other)
        timed.fire()
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
        // A start drops it.
        val g = Fake(dark = true, light = false)
        val again = Timed()
        again.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { g }) { true }
        DropPendingSwitchOnStart(again.sync::cancelPending).onActivityStarted(other)
        again.fire()
        assertEquals(emptyList<String>(), g.calls)
    }

    @Test
    fun aSwitchScheduledBeforeComingBackNeverRunsAfterALaterStopScheduledItsOwn() {
        val f = Fake(dark = true, light = false)
        val timed = Timed()
        timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true } // leave #1
        timed.sync.cancelPending() // back
        timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true } // leave #2
        timed.fire(0)
        assertEquals("the first timer is stale", emptyList<String>(), f.calls)
        timed.fire(1)
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    @Test
    fun aHoldOrACallThatCameDuringTheGraceKeepsTheSwitchPending() {
        val f = Fake(dark = true, light = false)
        val timed = Timed()
        var ok = false
        timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { ok }
        timed.fire()
        assertEquals(emptyList<String>(), f.calls)
        // Not settled: the next leave, with nothing in the way, goes through.
        ok = true
        assertTrue(timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { ok })
        timed.fire()
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    /** The real shape: the timer is held by the test, and the switch thread has a queue the test drains when it lets the thread run. */
    private class Queued {
        val timers = mutableListOf<Runnable>()
        val queue = ArrayDeque<Runnable>()
        val sync = IconSync({ queue.addLast(it) }) { _, task -> timers += task }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    @Test
    fun comingBackAfterTheGraceButBeforeTheQueuedWriteRunsStillCancelsIt() {
        val f = Fake(dark = true, light = false)
        val q = Queued()
        q.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true }
        q.timers.single().run() // the grace is over: the write is queued on the switch thread, behind something slow
        assertEquals(1, q.queue.size)
        q.sync.cancelPending() // the app is back before the thread gets to it
        q.drain()
        assertEquals("nothing was written", emptyList<String>(), sets(f))
        assertEquals(mapOf(Launcher.DARK to true, Launcher.LIGHT to false), f.state)
        // A cancelled switch settles nothing: the next real leave goes through.
        assertTrue(q.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { true })
        q.timers.last().run()
        q.drain()
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    @Test
    fun aHoldTakenAfterTheGraceButBeforeTheQueuedWriteRunsAlsoCancelsIt() {
        val f = Fake(dark = true, light = false)
        val q = Queued()
        var ok = true
        q.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(), { f }) { ok }
        q.timers.single().run()
        ok = false // a save started in the meantime
        q.drain()
        assertEquals(emptyList<String>(), sets(f))
    }

    @Test
    fun theStateThatIsAlreadyRightIsSettledEvenWhenTheWishWentStale() {
        // The check comes after the read: a phone that already shows the target needs no write and has nothing to cancel.
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        var asked = 0
        assertEquals(Outcome.UNCHANGED, AppIconSwitcher(f).apply(Launcher.DARK) { asked++; false })
        assertEquals(0, asked)
        assertEquals(Outcome.CANCELLED, AppIconSwitcher(f).apply(Launcher.LIGHT) { asked++; false })
        assertEquals(1, asked)
        assertEquals(emptyList<String>(), sets(f))
    }

    @Test
    fun aPhoneAlreadyOnTheTargetSchedulesNothingAndReadsNothing() {
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val timed = Timed()
        timed.sync.onStop(Launcher.DARK, AppIconPolicyTest.Stop(), { f }) { true }
        timed.fire()
        assertEquals("settled on Dark", 1, timed.timers.size)
        val again = AppIconPolicyTest.Stop()
        assertFalse(timed.sync.onStop(Launcher.DARK, again, { neverBuilt() }) { true })
        assertEquals(emptyList<String>(), again.reads)
        assertEquals("no timer either", 1, timed.timers.size)
    }

    @Test
    fun aStopThePolicyRefusesSchedulesNothing() {
        val timed = Timed()
        assertFalse(timed.sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop(held = true), { neverBuilt() }) { true })
        assertEquals(emptyList<Pair<Long, Runnable>>(), timed.timers)
    }
}
