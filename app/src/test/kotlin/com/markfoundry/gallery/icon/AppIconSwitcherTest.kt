package com.markfoundry.gallery.icon

import android.content.pm.PackageManager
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
        val sync = IconSync { it.run() }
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
        val sync = IconSync { it.run() }
        sync.request(Launcher.LIGHT, f)
        sync.request(Launcher.LIGHT, f)
        assertEquals("both requests tried", listOf("set LIGHT true", "set LIGHT true"), sets(f))
    }

    @Test
    fun requestsQueuedBehindEachOtherRunInOrderAndSeeWhatTheEarlierOneDid() {
        val queue = ArrayDeque<Runnable>()
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val sync = IconSync { queue.addLast(it) }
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
        val sync = IconSync { it.run() }
        val first = AppIconPolicyTest.Stop()
        assertTrue("the first stop of the process asks, and settles on Dark", sync.onStop(Launcher.DARK, first) { f })
        assertTrue(first.reads.isNotEmpty())
        val callsAfterFirst = f.calls.size
        repeat(5) {
            val stop = AppIconPolicyTest.Stop()
            assertFalse(sync.onStop(Launcher.DARK, stop) { neverBuilt() })
            assertEquals("no fact is read, so no system call is made", emptyList<String>(), stop.reads)
        }
        assertEquals(callsAfterFirst, f.calls.size)
    }

    @Test
    fun aStopThePolicyRefusesSwitchesNothingAndSettlesNothing() {
        val f = Fake(dark = true, light = false)
        val sync = IconSync { it.run() }
        for (stop in listOf(AppIconPolicyTest.Stop(held = true), AppIconPolicyTest.Stop(handedOff = true), AppIconPolicyTest.Stop(top = false), AppIconPolicyTest.Stop(interactive = false), AppIconPolicyTest.Stop(inCall = true), AppIconPolicyTest.Stop(changing = true))) {
            assertFalse(sync.onStop(Launcher.LIGHT, stop) { neverBuilt() })
        }
        assertEquals(emptyList<String>(), f.calls)
        // Still pending: the next stop that is a real leave switches.
        assertTrue(sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop()) { f })
        assertEquals(listOf("set LIGHT true", "set DARK false"), sets(f))
    }

    @Test
    fun aChangedWishIsAskedAboutEvenAfterTheOldOneSettled() {
        val f = Fake(Launcher.DARK.enabledInManifest, Launcher.LIGHT.enabledInManifest)
        val sync = IconSync { it.run() }
        assertTrue(sync.onStop(Launcher.DARK, AppIconPolicyTest.Stop()) { f })
        val stop = AppIconPolicyTest.Stop()
        assertTrue(sync.onStop(Launcher.LIGHT, stop) { f })
        assertTrue(stop.reads.isNotEmpty())
        assertEquals(mapOf(Launcher.DARK to false, Launcher.LIGHT to true), f.state)
    }

    @Test
    fun aFailedSwitchIsNotSettledSoTheNextStopAsksAgain() {
        val f = Fake(dark = true, light = false, refuse = Launcher.LIGHT to true)
        val sync = IconSync { it.run() }
        assertTrue(sync.onStop(Launcher.LIGHT, AppIconPolicyTest.Stop()) { f })
        val again = AppIconPolicyTest.Stop()
        assertTrue(sync.onStop(Launcher.LIGHT, again) { f })
        assertTrue(again.reads.isNotEmpty())
    }
}
