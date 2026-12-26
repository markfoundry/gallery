package com.markfoundry.gallery.icon

import com.markfoundry.gallery.settings.AppIconChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIconPolicyTest {
    @Test
    fun everyChoiceInBothPhoneThemes() {
        // choice, phone is dark -> the launcher entry
        val table = listOf(
            Triple(AppIconChoice.DARK, true, Launcher.DARK),
            Triple(AppIconChoice.DARK, false, Launcher.DARK),
            Triple(AppIconChoice.LIGHT, true, Launcher.LIGHT),
            Triple(AppIconChoice.LIGHT, false, Launcher.LIGHT),
            Triple(AppIconChoice.SYSTEM, true, Launcher.DARK),
            Triple(AppIconChoice.SYSTEM, false, Launcher.LIGHT),
        )
        for ((choice, dark, want) in table) assertEquals("$choice, phone dark = $dark", want, AppIconPolicy.target(choice, dark))
        // The table covers every choice: a new one needs a row here.
        assertEquals(AppIconChoice.entries.toSet(), table.map { it.first }.toSet())
    }

    /** A stop as the policy sees it, with every read written down (the order is part of the contract: system calls come last). */
    class Stop(changing: Boolean = false, finishing: Boolean = false, held: Boolean = false, handedOff: Boolean = false, interactive: Boolean = true, inCall: Boolean = false, top: Boolean = true) : StopFacts {
        private val fChanging = changing
        private val fFinishing = finishing
        private val fHeld = held
        private val fHandedOff = handedOff
        private val fInteractive = interactive
        private val fInCall = inCall
        private val fTop = top
        val reads = mutableListOf<String>()
        override val changingConfigurations: Boolean get() = fChanging.also { reads += "changing" }
        override val finishing: Boolean get() = fFinishing.also { reads += "finishing" }
        override val held: Boolean get() = fHeld.also { reads += "held" }
        override val handedOff: Boolean get() = fHandedOff.also { reads += "handedOff" }
        override val interactive: Boolean get() = fInteractive.also { reads += "interactive" }
        override val inCall: Boolean get() = fInCall.also { reads += "inCall" }
        override val taskTopIsMainActivity: Boolean get() = fTop.also { reads += "top" }
    }

    @Test
    fun theNamedCases() {
        // Home with the screen on and nothing running: switch.
        assertTrue(AppIconPolicy.mayApplyOnStop(Stop()))
        // Into a picker or share sheet of the task (something else on top): no.
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(top = false)))
        // Screen off: no. A call ringing or going on: no.
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(interactive = false)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(inCall = true)))
        // Work that dies with the task is running (a save, a replace, the editor open): no, whatever else is true.
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(held = true)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(held = true, finishing = true)))
        // The app handed the user to another activity, even one in a task of its own (MainActivity is then the top of its own task): no.
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(handedOff = true)))
        // The user backed out: yes, even with the screen off. Recreation: never.
        assertTrue(AppIconPolicy.mayApplyOnStop(Stop(finishing = true, interactive = false, top = false)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(changing = true, finishing = true)))
        // The answers that must not depend on the order the checks are written in: backing out never beats a hold or a hand-off, and a
        // recreation beats everything (rotation, a theme change that recreates the activity: it is coming straight back).
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(handedOff = true, finishing = true)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(changing = true, held = true)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(changing = true, handedOff = true)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(changing = true, finishing = true, interactive = false, top = false)))
        // Each way of "still in front of the user" on its own, and all of them together, still say no.
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(interactive = false, inCall = true, top = false)))
        assertFalse(AppIconPolicy.mayApplyOnStop(Stop(held = true, handedOff = true, inCall = true, top = false)))
        // Backing out of the app while a call is going passes this check: the call is asked again when the grace is over and again right
        // before the write (IconSync), which is what keeps the switch from being made during the call.
        assertTrue(AppIconPolicy.mayApplyOnStop(Stop(finishing = true, inCall = true)))
    }

    @Test
    fun theFactsThatCostASystemCallAreReadLastAndOnlyWhenNeeded() {
        val cheap = listOf("changing", "held", "handedOff", "finishing")
        // Recreation, a hold and a hand-off each end the question before any system call.
        for (stop in listOf(Stop(changing = true), Stop(held = true), Stop(handedOff = true), Stop(finishing = true))) {
            AppIconPolicy.mayApplyOnStop(stop)
            assertTrue("only the cheap facts: ${stop.reads}", stop.reads.all { it in cheap })
        }
        // The slowest one, the task's top activity, is asked last and only when the screen is on and no call is going.
        val all = Stop()
        AppIconPolicy.mayApplyOnStop(all)
        assertEquals(listOf("changing", "held", "handedOff", "finishing", "interactive", "inCall", "top"), all.reads)
        val off = Stop(interactive = false)
        AppIconPolicy.mayApplyOnStop(off)
        assertFalse("top" in off.reads || "inCall" in off.reads)
        val call = Stop(inCall = true)
        AppIconPolicy.mayApplyOnStop(call)
        assertFalse("top" in call.reads)
    }

    @Test
    fun theTopOfTheTaskIsMainActivityByItsOwnNameOrByThatOfEitherLauncherEntry() {
        val main = "com.markfoundry.gallery.MainActivity"
        assertTrue(AppIconPolicy.isMainActivityOnTop(main, main))
        // The two entries are MainActivity under another name: if the system reports the entry's name, it is still MainActivity.
        for (launcher in Launcher.entries) assertTrue(AppIconPolicy.isMainActivityOnTop(launcher.alias, main))
        assertFalse(AppIconPolicy.isMainActivityOnTop("com.android.documentsui.picker.PickActivity", main))
        assertFalse(AppIconPolicy.isMainActivityOnTop("com.markfoundry.gallery.ui.open.OpenWithActivity", main))
        assertFalse(AppIconPolicy.isMainActivityOnTop(null, main))
        assertFalse(AppIconPolicy.isMainActivityOnTop("", main))
    }

    @Test
    fun theOtherEntryIsTheOtherOne() {
        assertEquals(Launcher.LIGHT, Launcher.DARK.other)
        assertEquals(Launcher.DARK, Launcher.LIGHT.other)
    }

    @Test
    fun exactlyOneEntryIsOnInTheManifestByDefault() {
        assertEquals(1, Launcher.entries.count { it.enabledInManifest })
        assertTrue(Launcher.DARK.enabledInManifest)
        assertFalse(Launcher.LIGHT.enabledInManifest)
    }

    @Test
    fun theDefaultChoiceNeverMovesOffTheDarkEntry() {
        // An app nobody changed the setting of is never switched, whatever the phone's theme does.
        for (dark in listOf(true, false)) assertEquals(Launcher.DARK, AppIconPolicy.target(com.markfoundry.gallery.settings.AppSettings().appIcon, dark))
    }
}
