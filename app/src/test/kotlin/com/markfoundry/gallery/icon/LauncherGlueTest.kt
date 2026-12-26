package com.markfoundry.gallery.icon

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android glue around the launcher switch that a plain JVM test cannot run (docs/ICON.md, "Light and dark"): each rule here is
 * pinned by reading the source, and each was mutation-checked (delete the line, see this fail).
 */
class LauncherGlueTest {
    private fun code(path: String) = SourceScan.code(File(SourceScan.main, path))

    private fun body(text: String, header: String): String {
        val start = text.indexOf(header)
        assertTrue("$header exists", start >= 0)
        val open = text.indexOf('{', start)
        return text.substring(open, SourceScan.close(text, open))
    }

    // --- the stop ---------------------------------------------------------------------------------------------------------------

    @Test
    fun theStopFactsAreReadFromTheRealSources() {
        val glue = code("icon/AppIconSwitcher.kt")
        val stop = glue.substring(glue.indexOf("internal class ActivityStop("))
        for (needed in listOf(
            Regex("""override val changingConfigurations: Boolean get\(\) = activity\.isChangingConfigurations"""),
            Regex("""override val finishing: Boolean get\(\) = activity\.isFinishing"""),
            Regex("""override val held: Boolean get\(\) = IconSwitchHold\.held"""),
            Regex("""override val interactive: Boolean get\(\) = activity\.getSystemService\(PowerManager::class\.java\)\?\.isInteractive \?: false"""),
            Regex("""AudioManager\.MODE_NORMAL"""),
            Regex("""appTasks"""),
            Regex("""AppIconPolicy\.isMainActivityOnTop\(task\?\.taskInfo\?\.topActivity\?\.className, activity\.javaClass\.name\)"""),
        )) assertTrue(needed.pattern, needed.containsMatchIn(stop))
        // The task is looked up by the activity's own task id, not "the first task".
        assertTrue(Regex("""it\.taskInfo\?\.taskId == activity\.taskId""").containsMatchIn(stop))
        // Unknown is "no": a task that cannot be read is not MainActivity, a call that cannot be told is a call.
        assertTrue(Regex("""catch \(e: RuntimeException\) \{[^}]*false""").containsMatchIn(stop.substring(stop.indexOf("taskTopIsMainActivity"))))
        assertTrue(Regex("""\?: true""").containsMatchIn(stop.substring(stop.indexOf("inCall"), stop.indexOf("taskTopIsMainActivity"))))
    }

    @Test
    fun theDecisionReturnsBeforeAnyFactWhenTheEntryIsAlreadyRight() {
        val glue = code("icon/AppIconSwitcher.kt")
        val onStop = body(glue, "fun onStop(target: Launcher, facts: StopFacts")
        val settled = onStop.indexOf("if (settled == target) return false")
        val policy = onStop.indexOf("AppIconPolicy.mayApplyOnStop(facts)")
        val request = onStop.indexOf("request(target, components())")
        assertTrue("settled is checked", settled >= 0)
        assertTrue("then the policy, then the request", settled < policy && policy < request)
        assertTrue(Regex("""if \(!AppIconPolicy\.mayApplyOnStop\(facts\)\) return false""").containsMatchIn(onStop))
        // The activity's entry point only hands the facts and a lazy package manager to it.
        val entry = body(glue, "fun onActivityStopped(")
        assertTrue(Regex("""SYNC\.onStop\(target, ActivityStop\(activity, handedOff\)\)""").containsMatchIn(entry))
        assertFalse("no fact is read before the decision", entry.contains("isInteractive") || entry.contains("appTasks"))
    }

    // --- MainActivity -----------------------------------------------------------------------------------------------------------

    @Test
    fun mainActivityRemembersEveryHandOffAndForgetsItWhenItIsBackInFront() {
        val main = code("MainActivity.kt")
        // Both launch paths (activities and intent senders) set the flag before they start anything, and undo it when nothing started.
        val activities = body(main, "override fun startActivityForResult(")
        assertTrue(activities.indexOf("handedOff = true") in 0 until activities.indexOf("super.startActivityForResult("))
        assertTrue(Regex("""catch \(e: RuntimeException\) \{\s*handedOff = false""").containsMatchIn(activities))
        val senders = body(main, "override fun startIntentSenderForResult(")
        assertTrue(senders.indexOf("handedOff = true") in 0 until senders.indexOf("super.startIntentSenderForResult("))
        assertTrue(Regex("""catch \(e: IntentSender\.SendIntentException\) \{\s*handedOff = false""").containsMatchIn(senders))
        assertTrue(Regex("""catch \(e: RuntimeException\) \{\s*handedOff = false""").containsMatchIn(senders))
        // Cleared when the activity is in front again: started, or resumed (a translucent dialog never stops it).
        assertTrue(body(main, "override fun onStart()").contains("handedOff = false"))
        assertTrue(body(main, "override fun onResume()").contains("handedOff = false"))
        // And it is what the stop is told.
        assertTrue(body(main, "override fun onStop()").contains("AppIconSwitcher.onActivityStopped(this, it, handedOff)"))
        // Never cleared anywhere else (a stray reset would let a hand-off's stop through).
        assertEquals(6, Regex("""handedOff = false""").findAll(main).count())
        assertEquals(2, Regex("""handedOff = true""").findAll(main).count())
    }

    @Test
    fun theWantedEntryIsWrittenDownFromCompositionExactlyOnce() {
        val main = code("MainActivity.kt")
        assertEquals(1, Regex("""SideEffect \{ wantedLauncher = launcher \}""").findAll(main).count())
        assertEquals("nothing else assigns it", 1, Regex("""wantedLauncher\s*=""").findAll(main).count())
        val effect = main.indexOf("SideEffect { wantedLauncher = launcher }")
        assertTrue("after the launcher is computed", main.indexOf("val launcher = AppIconPolicy.target(") in 0 until effect)
    }

    // --- the hand-offs ----------------------------------------------------------------------------------------------------------

    @Test
    fun noChooserOrShareOrViewStartsInANewTask() {
        // A chooser (or any hand-off) in a task of its own leaves MainActivity as the top of its own task, and the switch would remove it
        // with the user's photo being shared. Only the intents that open the APP in a task are allowed to say NEW_TASK.
        val allowed = setOf("AppLaunch.kt", "ui/open/OpenWithActivity.kt")
        val hits = SourceScan.files().filter { (_, f) -> SourceScan.code(f).contains("FLAG_ACTIVITY_NEW_TASK") }.map { it.first }
        assertEquals(allowed, hits.toSet())
    }

    // --- notifications and "Open" taps ------------------------------------------------------------------------------------------

    @Test
    fun appLaunchOpensMainActivityByNameAsALauncherStart() {
        val text = code("AppLaunch.kt")
        val intent = text.substring(text.indexOf("fun intent("))
        for (needed in listOf(
            Regex("""Intent\(Intent\.ACTION_MAIN\)"""),
            Regex("""\.addCategory\(Intent\.CATEGORY_LAUNCHER\)"""),
            Regex("""\.setComponent\(ComponentName\(context, MainActivity::class\.java\)\)"""),
            Regex("""\.setFlags\(Intent\.FLAG_ACTIVITY_NEW_TASK or Intent\.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED\)"""),
        )) assertTrue(needed.pattern, needed.containsMatchIn(intent))
        // It names MainActivity, never one of the two launcher entries (one of them is always disabled).
        assertFalse(text.contains("Launcher"))
    }
}
