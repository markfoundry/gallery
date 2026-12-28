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

    /** The body of a function whose parameters may hold a lambda default (`= { true }`): the brace after the closing parenthesis. */
    private fun fnBody(text: String, header: String): String {
        val start = text.indexOf(header)
        assertTrue("$header exists", start >= 0)
        val open = Regex("""\)(?:: \w+)? \{""").find(text, start)!!.range.last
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
            Regex("""override val inCall: Boolean get\(\) = callIsGoing\(activity\)"""),
            Regex("""appTasks"""),
            Regex("""AppIconPolicy\.isMainActivityOnTop\(task\?\.taskInfo\?\.topActivity\?\.className, activity\.javaClass\.name\)"""),
        )) assertTrue(needed.pattern, needed.containsMatchIn(stop))
        // The task is looked up by the activity's own task id, not "the first task".
        assertTrue(Regex("""it\.taskInfo\?\.taskId == activity\.taskId""").containsMatchIn(stop))
        // Unknown is "no": a task that cannot be read is not MainActivity, a call that cannot be told is a call.
        assertTrue(Regex("""catch \(e: RuntimeException\) \{[^}]*false""").containsMatchIn(stop.substring(stop.indexOf("taskTopIsMainActivity"))))
        // The call check (also used again when the grace is over): the audio mode, no permission; unknown is "a call".
        val call = glue.substring(glue.indexOf("internal fun callIsGoing("), glue.indexOf("internal class ActivityStop("))
        assertTrue(Regex("""getSystemService\(AudioManager::class\.java\)\?\.mode\?\.let \{ it != AudioManager\.MODE_NORMAL \} \?: true""").containsMatchIn(call))
        assertTrue(Regex("""catch \(e: RuntimeException\) \{[^}]*true""").containsMatchIn(call))
    }

    @Test
    fun theDecisionReturnsBeforeAnyFactWhenTheEntryIsAlreadyRight() {
        val glue = code("icon/AppIconSwitcher.kt")
        val onStop = body(glue, "fun onStop(target: Launcher, facts: StopFacts")
        val settled = onStop.indexOf("if (settled == target) return false")
        val policy = onStop.indexOf("AppIconPolicy.mayApplyOnStop(facts)")
        val schedule = onStop.indexOf("later(AppIconSwitcher.GRACE_MS)")
        assertTrue("settled is checked", settled >= 0)
        assertTrue("then the policy, then the timer", settled < policy && policy < schedule)
        assertTrue(Regex("""if \(!AppIconPolicy\.mayApplyOnStop\(facts\)\) return false""").containsMatchIn(onStop))
        // The switch is made after the grace only for the stop that scheduled it, and only if the hold and the call check still say yes.
        assertTrue(Regex("""val asked = generation\.get\(\)""").containsMatchIn(onStop))
        assertTrue(Regex("""val stillWanted = \{ generation\.get\(\) == asked && stillOk\(\) \}""").containsMatchIn(onStop))
        assertTrue(Regex("""if \(stillWanted\(\)\) request\(target, phone, stillWanted\)""").containsMatchIn(onStop))
        // The write asks again, on the switch thread and inside the lock, right before the package manager is called.
        val request = fnBody(glue, "fun request(target: Launcher, components: LauncherComponents")
        assertTrue(Regex("""AppIconSwitcher\(components\)\.apply\(target, stillWanted\)""").containsMatchIn(request))
        assertTrue(Regex("""outcome == AppIconSwitcher\.Outcome\.SWITCHED \|\| outcome == AppIconSwitcher\.Outcome\.UNCHANGED\) settled = target""").containsMatchIn(request))
        val apply = fnBody(glue, "fun apply(target: Launcher, stillWanted")
        val lock = apply.indexOf("synchronized(LOCK)")
        val check = apply.indexOf("if (!stillWanted()) return Outcome.CANCELLED")
        assertTrue("inside the lock, before the write", lock in 0 until check && check < apply.indexOf("components.setAll("))
        assertTrue(Regex("""fun cancelPending\(\) \{\s*generation\.incrementAndGet\(\)""").containsMatchIn(glue))
        // The activity's entry point only hands the facts and a lazy package manager to it, and re-checks the hold and the call later.
        val entry = body(glue, "fun onActivityStopped(")
        assertTrue(Regex("""SYNC\.onStop\(target, ActivityStop\(activity, handedOff\), \{ PackageLauncherComponents\(app\) \}\)""").containsMatchIn(entry))
        assertTrue(Regex("""!IconSwitchHold\.held && !callIsGoing\(app\)""").containsMatchIn(entry))
        assertFalse("no fact is read before the decision", entry.contains("isInteractive") || entry.contains("appTasks"))
        assertTrue(Regex("""fun cancelPendingSwitch\(\) = SYNC\.cancelPending\(\)""").containsMatchIn(glue))
        assertTrue(Regex("""const val GRACE_MS = 3_000L""").containsMatchIn(glue))
        assertTrue(Regex("""IconSync\(POOL\) \{ delayMs, task -> POOL\.schedule\(task, delayMs, TimeUnit\.MILLISECONDS\) \}""").containsMatchIn(glue))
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
        // Forgotten when the activity is RESUMED, and only then. onStart also runs when the user comes back to a task whose share sheet is
        // still on top (a translucent chooser: started, never resumed); clearing there let a later pick that opens its own task switch.
        assertTrue(body(main, "override fun onResume()").contains("handedOff = false"))
        if (main.contains("override fun onStart()")) assertFalse("onStart never touches the flag", body(main, "override fun onStart()").contains("handedOff"))
        // And it is what the stop is told.
        assertTrue(body(main, "override fun onStop()").contains("AppIconSwitcher.onActivityStopped(this, it, handedOff)"))
        // Never cleared anywhere else (a stray reset would let a hand-off's stop through): the declaration, onResume, the catch of the
        // activities' launch and the two catches of the senders' launch.
        assertEquals(5, Regex("""handedOff = false""").findAll(main).count())
        assertEquals(2, Regex("""handedOff = true""").findAll(main).count())
    }

    // --- coming back ------------------------------------------------------------------------------------------------------------

    @Test
    fun anyActivityOfTheAppStartingDropsASwitchThatIsWaitingOutItsGrace() {
        // A quick Home and back must not be thrown out a second later, and neither must a photo opened from another app: OpenWithActivity
        // is its own activity (in the sender's task or one of its own), so MainActivity's onStart alone is not enough.
        val glue = code("icon/AppIconSwitcher.kt")
        val callbacks = glue.substring(glue.indexOf("internal class DropPendingSwitchOnStart("), glue.indexOf("internal fun callIsGoing("))
        assertTrue(Regex("""Application\.ActivityLifecycleCallbacks""").containsMatchIn(callbacks))
        assertTrue(Regex("""override fun onActivityStarted\(activity: Activity\) = cancel\(\)""").containsMatchIn(callbacks))
        assertEquals("cancel is only ever called from the start", 1, Regex("""\bcancel\(\)""").findAll(callbacks).count())
        // Registered for the whole application, with the real cancel.
        assertTrue(Regex("""fun watchActivityStarts\(app: Application\) = app\.registerActivityLifecycleCallbacks\(DropPendingSwitchOnStart\(::cancelPendingSwitch\)\)""").containsMatchIn(glue))
        val app = body(code("GalleryApp.kt"), "override fun onCreate()")
        assertEquals(1, Regex("""AppIconSwitcher\.watchActivityStarts\(this\)""").findAll(app).count())
        // ... and GalleryApp is the Application class the manifest names, so that call runs for every start of the process.
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("android:name=\".GalleryApp\""))
        // The drop is the one thing the callback does: it goes through the same generation counter as a stop does.
        assertTrue(Regex("""fun cancelPendingSwitch\(\) = SYNC\.cancelPending\(\)""").containsMatchIn(glue))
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
        val allowed = setOf("AppLaunch.kt")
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
            Regex("""\.setFlags\(FLAGS\)"""),
        )) assertTrue(needed.pattern, needed.containsMatchIn(intent))
        // Single top: a tap on a running app reaches its onNewIntent instead of stacking a second MainActivity (seen on an emulator).
        assertTrue(Regex("""const val FLAGS = Intent\.FLAG_ACTIVITY_NEW_TASK or Intent\.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent\.FLAG_ACTIVITY_SINGLE_TOP""").containsMatchIn(text))
        // It names MainActivity, never one of the two launcher entries (one of them is always disabled).
        assertFalse(text.contains("Launcher"))
    }
}
