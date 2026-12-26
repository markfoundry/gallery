package com.markfoundry.gallery.icon

import com.markfoundry.gallery.SourceScan
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The launcher entries in the SOURCE manifest (docs/ICON.md, "Light and dark"): two aliases of MainActivity, exactly one enabled, the
 * names the switcher uses, the reviewed list of exported components that Play's check compares the real bundle with, and no code that
 * asks the package manager for "the" launch intent (it would freeze whichever entry is enabled into a notification).
 */
class LauncherManifestTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val packageName = "com.markfoundry.gallery"
    private val manifestFile = File("src/main/AndroidManifest.xml")
    private val application = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        .parse(manifestFile).documentElement.getElementsByTagName("application").item(0) as Element

    private fun components(vararg tags: String): List<Element> =
        tags.flatMap { tag -> (0 until application.getElementsByTagName(tag).length).map { application.getElementsByTagName(tag).item(it) as Element } }

    private fun Element.android(name: String): String = getAttributeNS(ns, name)

    private fun Element.launcherFilter(): Boolean = (0 until getElementsByTagName("intent-filter").length).any { i ->
        val f = getElementsByTagName("intent-filter").item(i) as Element
        fun has(tag: String, value: String) = (0 until f.getElementsByTagName(tag).length).any { (f.getElementsByTagName(tag).item(it) as Element).android("name") == value }
        has("action", "android.intent.action.MAIN") && has("category", "android.intent.category.LAUNCHER")
    }

    private val entries get() = components("activity", "activity-alias").filter { it.launcherFilter() }

    @Test
    fun exactlyOneLauncherEntryIsEnabledByDefaultAndItIsTheDarkOne() {
        val enabled = entries.filter { it.android("enabled") != "false" }
        assertEquals(listOf(".LauncherDark"), enabled.map { it.android("name") })
        assertEquals(setOf(".LauncherDark", ".LauncherLight"), entries.map { it.android("name") }.toSet())
        assertTrue(entries.all { it.tagName == "activity-alias" })
    }

    @Test
    fun mainActivityHasNoLauncherEntryOfItsOwnButKeepsItsConfigChanges() {
        val main = components("activity").single { it.android("name") == ".MainActivity" }
        assertFalse(main.launcherFilter())
        assertEquals(0, main.getElementsByTagName("intent-filter").length)
        // uiMode is handled by the activity: a phone theme change reaches the running app without a restart.
        assertTrue(main.android("configChanges").split("|").contains("uiMode"))
        assertEquals("true", main.android("exported"))
        // The launcher category appears in the two aliases and nowhere else.
        assertEquals(2, Regex("android.intent.category.LAUNCHER").findAll(manifestFile.readText()).count())
    }

    @Test
    fun theAliasNamesAndDefaultsAreTheOnesTheSwitcherUses() {
        for (launcher in Launcher.entries) {
            val alias = entries.single { "$packageName${it.android("name")}" == launcher.alias }
            assertEquals(launcher.alias, "$packageName${alias.android("name")}")
            assertEquals(launcher.toString(), launcher.enabledInManifest, alias.android("enabled") != "false")
        }
        assertEquals(Launcher.entries.size, entries.size)
    }

    @Test
    fun theAliasNamesAreFrozen() {
        // The package manager keeps each alias's enabled state across updates, so a rename or a removal can leave a phone with no launcher
        // entry (docs/ICON.md, "Frozen alias names"). The names are literals here ON PURPOSE: a rename of the manifest, Launcher and the
        // reviewed list together must still fail this.
        val dark = "com.markfoundry.gallery.LauncherDark"
        val light = "com.markfoundry.gallery.LauncherLight"
        assertEquals(dark, Launcher.DARK.alias)
        assertEquals(light, Launcher.LIGHT.alias)
        assertEquals(setOf("$packageName.LauncherDark", "$packageName.LauncherLight"), setOf(dark, light))
        val aliases = components("activity-alias").map { it.android("name") }
        assertTrue(".LauncherDark" in aliases && ".LauncherLight" in aliases)
        val reviewed = File("../tools/play/release-manifest.reviewed.txt").readLines().map { it.trim() }
        assertTrue("exported $dark" in reviewed && "exported $light" in reviewed)
        // The rule is written where the next person changes the manifest, and in the doc.
        assertTrue(manifestFile.readText().contains("FROZEN"))
        assertTrue(File("../docs/ICON.md").readText().contains("Frozen alias names"))
    }

    @Test
    fun bothAliasesOpenMainActivityWithTheAppsLabelAndTheirOwnIcon() {
        val byName = entries.associateBy { it.android("name") }
        for ((name, icon) in mapOf(".LauncherDark" to "ic_launcher", ".LauncherLight" to "ic_launcher_light")) {
            val e = byName.getValue(name)
            assertEquals(".MainActivity", e.android("targetActivity"))
            assertEquals("true", e.android("exported"))
            assertEquals("@string/app_name", e.android("label"))
            assertEquals("@mipmap/$icon", e.android("icon"))
            assertTrue("$icon adaptive icon", File("src/main/res/mipmap-anydpi/$icon.xml").isFile)
        }
        // Each adaptive icon uses its own colour layers and the shared themed layer.
        val dark = File("src/main/res/mipmap-anydpi/ic_launcher.xml").readText()
        val light = File("src/main/res/mipmap-anydpi/ic_launcher_light.xml").readText()
        assertTrue(dark.contains("@drawable/ic_launcher_background") && dark.contains("@drawable/ic_launcher_foreground"))
        assertTrue(light.contains("@drawable/ic_launcher_light_background") && light.contains("@drawable/ic_launcher_light_foreground"))
        assertTrue(dark.contains("@drawable/ic_launcher_monochrome") && light.contains("@drawable/ic_launcher_monochrome"))
        for (layer in listOf("ic_launcher_background", "ic_launcher_foreground", "ic_launcher_light_background", "ic_launcher_light_foreground")) {
            assertTrue(layer, File("src/main/res/drawable-nodpi/$layer.webp").isFile)
        }
    }

    @Test
    fun theReviewedListNamesEveryExportedActivityOfTheManifest() {
        val inManifest = components("activity", "activity-alias", "service", "receiver", "provider")
            .filter { it.android("exported") == "true" }
            .map { it.android("name").let { n -> if (n.startsWith(".")) packageName + n else n } }
            .toSortedSet()
        val reviewed = File("../tools/play/release-manifest.reviewed.txt").readLines()
            .map { it.trim() }.filter { it.startsWith("exported ") }
            .map { it.removePrefix("exported ").substringBefore(" ") }
            .filter { it.startsWith("$packageName.") }
            .toSortedSet()
        assertEquals(inManifest, reviewed)
        assertTrue("com.markfoundry.gallery.LauncherDark" in reviewed && "com.markfoundry.gallery.LauncherLight" in reviewed)
    }

    @Test
    fun theIconChangesOnlyInOnStopNeverWhileTheAppIsInFront() {
        // Disabling the entry that started the running task makes Android remove that task (seen on Android 15), so a change made in
        // front of the user, at the start or in an effect, would throw them out of the app. The one call is in MainActivity.onStop.
        val callers = SourceScan.files().filter { (rel, f) ->
            rel != "icon/AppIconSwitcher.kt" && Regex("""\bAppIconSwitcher\b|\bIconSync\b""")
                .containsMatchIn(SourceScan.code(f).lines().filterNot { it.trimStart().startsWith("import ") }.joinToString("\n"))
        }
        assertEquals(listOf("MainActivity.kt"), callers.map { it.first })
        val text = SourceScan.code(callers.single().second)
        assertEquals(1, Regex("""AppIconSwitcher\.onActivityStopped""").findAll(text).count())
        val stop = text.indexOf("override fun onStop()")
        assertTrue("MainActivity has onStop", stop >= 0)
        val body = text.substring(text.indexOf('{', stop), SourceScan.close(text, text.indexOf('{', stop)))
        assertTrue("the call is inside onStop", body.contains("AppIconSwitcher.onActivityStopped"))
        for (forbidden in listOf("LaunchedEffect", "DisposableEffect", "rememberCoroutineScope", "lifecycleScope")) assertFalse(forbidden, text.contains(forbidden))
    }

    @Test
    fun theStopGlueAsksThePolicyBeforeItSwitchesAndWatchesTheScreenAndTheTask() {
        // A stop that is the app going into a picker of its own task, or the screen going off, must not switch (it removes the task).
        val glue = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/icon/AppIconSwitcher.kt"))
        val start = glue.indexOf("fun onActivityStopped(")
        assertTrue(start >= 0)
        val body = glue.substring(glue.indexOf('{', start), SourceScan.close(glue, glue.indexOf('{', start)))
        for (needed in listOf("AppIconPolicy.mayApplyOnStop(", "isInteractive", "isFinishing", "isChangingConfigurations", "taskTopIs(")) assertTrue(needed, body.contains(needed))
        assertTrue("the policy is asked with the real facts and a no returns", Regex("""if \(!AppIconPolicy\.mayApplyOnStop\(activity\.isFinishing, activity\.isChangingConfigurations, interactive, topIsMain\)\) return""").containsMatchIn(body))
        assertTrue(Regex("""val interactive = .*\.isInteractive \?: false""").containsMatchIn(body))
        assertTrue(Regex("""val topIsMain = taskTopIs\(activity\)""").containsMatchIn(body))
        assertTrue("the switch is requested after the policy says yes", body.indexOf("mayApplyOnStop(") < body.indexOf("SYNC.request("))
        assertTrue(glue.contains("appTasks") && glue.contains("topActivity"))
    }

    @Test
    fun theWantedEntryFollowsThePhonesThemeNotTheAppsThemeSetting() {
        // "Match phone theme": isSystemInDarkTheme() reads the activity's configuration, which only the phone changes (the app's own Theme
        // setting is applied in Compose, never through AppCompatDelegate or a configuration override).
        val main = SourceScan.code(File("src/main/kotlin/com/markfoundry/gallery/MainActivity.kt"))
        assertTrue(Regex("""AppIconPolicy\.target\(settings\.appIcon,\s*isSystemInDarkTheme\(\)\)""").containsMatchIn(main))
        assertFalse(main.contains("themeMode"))
        val hits = SourceScan.files().filter { (_, f) -> Regex("""setDefaultNightMode|setApplicationNightMode|AppCompatDelegate|createConfigurationContext""").containsMatchIn(SourceScan.code(f)) }.map { it.first }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun noCodeAsksThePackageManagerForTheLaunchIntent() {
        // A notification built with it would keep pointing at whichever launcher entry was enabled when it was posted: use AppLaunch.
        val hits = SourceScan.files().filter { (_, f) -> SourceScan.code(f).contains("getLaunchIntentForPackage") }.map { it.first }
        assertEquals(emptyList<String>(), hits)
    }
}
