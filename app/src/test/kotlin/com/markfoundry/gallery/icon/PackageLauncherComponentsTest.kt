package com.markfoundry.gallery.icon

import android.content.pm.PackageManager
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.icon.AppIconSwitcher.Outcome
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the switch asks the package manager for: how many calls, in which order, with which flags, per Android version. */
class PackageLauncherComponentsTest {
    private class Port : ComponentPort {
        val calls = mutableListOf<String>()
        val flagsSeen = mutableListOf<Int>()
        val settings = mutableMapOf<Launcher, Int>()

        override fun enabledSetting(launcher: Launcher): Int = settings[launcher] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

        override fun setEnabledSetting(launcher: Launcher, state: Int, flags: Int) {
            calls += "one $launcher ${name(state)}"
            flagsSeen += flags
            settings[launcher] = state
        }

        override fun setEnabledSettings(changes: List<ComponentChange>) {
            calls += "batch " + changes.joinToString(", ") { "${it.launcher} ${name(it.state)}" }
            changes.forEach { flagsSeen += it.flags; settings[it.launcher] = it.state }
        }

        private fun name(state: Int) = when (state) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> "on"
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED -> "off"
            else -> "state$state"
        }
    }

    private fun switchTo(target: Launcher, sdk: Int, port: Port = Port()): Port {
        assertEquals(Outcome.SWITCHED, AppIconSwitcher(PackageLauncherComponents(port, sdk)).apply(target))
        return port
    }

    @Test
    fun onAndroid13AndLaterTheSwitchIsOneCallWithTheEnableFirst() {
        for (sdk in listOf(33, 34, 35, 36)) {
            val port = switchTo(Launcher.LIGHT, sdk)
            assertEquals("sdk $sdk", listOf("batch LIGHT on, DARK off"), port.calls)
            val back = switchTo(Launcher.DARK, sdk, port.also { it.calls.clear() })
            assertEquals("sdk $sdk", listOf("batch DARK on, LIGHT off"), back.calls)
        }
    }

    @Test
    fun onAndroid11To12TheSwitchIsTwoCallsWithTheEnableFirst() {
        for (sdk in listOf(30, 31, 32)) {
            val port = switchTo(Launcher.LIGHT, sdk)
            assertEquals("sdk $sdk", listOf("one LIGHT on", "one DARK off"), port.calls)
        }
    }

    @Test
    fun aSwitchThatNeedsOneChangeIsOneSingleCallOnEveryVersion() {
        // Both entries on (a half-finished switch): only the disable is left.
        for (sdk in listOf(30, 33, 36)) {
            val port = Port().apply {
                settings[Launcher.DARK] = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                settings[Launcher.LIGHT] = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }
            switchTo(Launcher.DARK, sdk, port)
            assertEquals("sdk $sdk", listOf("one LIGHT off"), port.calls)
        }
    }

    @Test
    fun everyWriteSaysDontKillAppOnEveryVersion() {
        assertEquals(PackageManager.DONT_KILL_APP, PackageLauncherComponents.FLAGS)
        for (sdk in listOf(30, 32, 33, 36)) {
            val port = switchTo(Launcher.LIGHT, sdk)
            assertEquals(2, port.flagsSeen.size)
            assertTrue("sdk $sdk: ${port.flagsSeen}", port.flagsSeen.all { it == PackageManager.DONT_KILL_APP })
        }
    }

    @Test
    fun aStateThatAlreadyMatchesWritesNothing() {
        for (sdk in listOf(30, 36)) {
            val port = Port()
            assertEquals(Outcome.UNCHANGED, AppIconSwitcher(PackageLauncherComponents(port, sdk)).apply(Launcher.DARK))
            assertEquals(emptyList<String>(), port.calls)
        }
    }

    @Test
    fun theSwitcherMakesItsWritesAsOneBatchNeverEntryByEntry() {
        // A components fake that counts: one setAll per switch, never a setEnabled of its own.
        val seen = mutableListOf<String>()
        val components = object : LauncherComponents {
            val on = mutableMapOf(Launcher.DARK to true, Launcher.LIGHT to false)
            override fun isEnabled(launcher: Launcher) = on.getValue(launcher)
            override fun setEnabled(launcher: Launcher, enabled: Boolean) {
                seen += "setEnabled"
                on[launcher] = enabled
            }
            override fun setAll(changes: List<Pair<Launcher, Boolean>>) {
                seen += "setAll ${changes.joinToString { "${it.first} ${it.second}" }}"
                changes.forEach { (l, e) -> on[l] = e }
            }
        }
        AppIconSwitcher(components).apply(Launcher.LIGHT)
        assertEquals(listOf("setAll LIGHT true, DARK false"), seen)
    }

    @Test
    fun theRealPortPassesTheFlagsOnAndBatchesOnlyFrom33() {
        val text = SourceScan.code(File(SourceScan.main, "icon/AppIconSwitcher.kt"))
        val port = text.substring(text.indexOf("internal class AndroidComponentPort("), text.indexOf("internal class PackageLauncherComponents("))
        assertTrue(Regex("""setComponentEnabledSetting\(component\(launcher\), state, flags\)""").containsMatchIn(port))
        assertTrue(Regex("""PackageManager\.ComponentEnabledSetting\(component\(it\.launcher\), it\.state, it\.flags\)""").containsMatchIn(port))
        assertTrue(Regex("""if \(Build\.VERSION\.SDK_INT >= Build\.VERSION_CODES\.TIRAMISU\)""").containsMatchIn(port))
        // The app's own switcher gets the phone's real level.
        assertTrue(Regex("""constructor\(context: Context\) : this\(AndroidComponentPort\(context\), Build\.VERSION\.SDK_INT\)""").containsMatchIn(text))
        // And the logic decides on the injected level, with the same bar.
        assertTrue(Regex("""batches: Boolean get\(\) = sdk >= Build\.VERSION_CODES\.TIRAMISU""").containsMatchIn(text))
        // No write anywhere else in the app changes a component's state, so no one writes without the flag.
        val others = SourceScan.files().filter { (rel, f) -> rel != "icon/AppIconSwitcher.kt" && Regex("""setComponentEnabledSetting""").containsMatchIn(SourceScan.code(f)) }
        assertEquals(emptyList<String>(), others.map { it.first })
    }
}
