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

    @Test
    fun aStopSwitchesOnlyWhenTheUserHasLeftTheApp() {
        // finishing, changingConfigurations, interactive, taskTopIsMainActivity -> may switch
        val bools = listOf(false, true)
        for (finishing in bools) for (changing in bools) for (interactive in bools) for (top in bools) {
            val want = !changing && (finishing || (interactive && top))
            assertEquals("finishing=$finishing changing=$changing interactive=$interactive top=$top", want, AppIconPolicy.mayApplyOnStop(finishing, changing, interactive, top))
        }
        // Home with the screen on: switch. Into a picker of the task: no. Screen off: no. Back out of the app: yes. Recreation: no.
        assertTrue(AppIconPolicy.mayApplyOnStop(finishing = false, changingConfigurations = false, interactive = true, taskTopIsMainActivity = true))
        assertFalse(AppIconPolicy.mayApplyOnStop(finishing = false, changingConfigurations = false, interactive = true, taskTopIsMainActivity = false))
        assertFalse(AppIconPolicy.mayApplyOnStop(finishing = false, changingConfigurations = false, interactive = false, taskTopIsMainActivity = true))
        assertTrue(AppIconPolicy.mayApplyOnStop(finishing = true, changingConfigurations = false, interactive = false, taskTopIsMainActivity = false))
        assertFalse(AppIconPolicy.mayApplyOnStop(finishing = true, changingConfigurations = true, interactive = true, taskTopIsMainActivity = true))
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
