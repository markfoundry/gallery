package com.markfoundry.gallery.icon

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import com.markfoundry.gallery.log.Log
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What the switcher needs from the package manager, so the order of its calls can be tested. */
interface LauncherComponents {
    /** Whether the entry is enabled now. A component that was never switched reports its manifest default, never "default". */
    fun isEnabled(launcher: Launcher): Boolean

    fun setEnabled(launcher: Launcher, enabled: Boolean)

    /** All [changes] of one switch, in order (the enable first). One by one unless the implementation can do better. */
    fun setAll(changes: List<Pair<Launcher, Boolean>>) {
        changes.forEach { (launcher, enabled) -> setEnabled(launcher, enabled) }
    }
}

/**
 * Makes one of the two launcher entries the enabled one (docs/ICON.md, "Light and dark"). The target is enabled FIRST and the other
 * disabled after it, so the app is never without a launcher entry, and a call that finds the state already right makes no change.
 * Never throws: a package manager that refuses is logged (class and place, no text) and the icon stays as it was.
 *
 * WHEN to call it matters: disabling the entry that started the running task makes Android remove that whole task (seen on Android 15:
 * the app goes to the home screen, `DONT_KILL_APP` or not; a document picker on top of it goes too). So it is called from
 * `MainActivity.onStop` only, and only when the user has left the app ([onActivityStopped], [AppIconPolicy.mayApplyOnStop]); a guard test
 * pins both.
 */
class AppIconSwitcher(private val components: LauncherComponents) {
    /** [CANCELLED]: [stillWanted] said no right before the write, and nothing was written. */
    enum class Outcome { UNCHANGED, SWITCHED, FAILED, CANCELLED }

    /**
     * [stillWanted] is asked once more inside the lock, right before the write (never when the state is already right): the switch was
     * queued behind other work on one thread, and the app coming back, a hold or a call can land between the decision and this moment.
     */
    fun apply(target: Launcher, stillWanted: () -> Boolean = { true }): Outcome {
        synchronized(LOCK) {
            try {
                val targetOn = components.isEnabled(target)
                val otherOn = components.isEnabled(target.other)
                if (targetOn && !otherOn) return Outcome.UNCHANGED
                if (!stillWanted()) return Outcome.CANCELLED
                // The enable first, then the disable: the app is never without an entry. One call when the phone can do it in one.
                components.setAll(buildList { if (!targetOn) add(target to true); if (otherOn) add(target.other to false) })
                Log.i(TAG, "apply: launcher icon is now $target")
                return Outcome.SWITCHED
            } catch (e: Exception) {
                Log.w(TAG, "apply: could not switch the launcher icon to $target", e)
                return Outcome.FAILED
            }
        }
    }

    companion object {
        private const val TAG = "AppIconSwitcher"

        /** One process-wide lock: two runs never interleave their calls. */
        private val LOCK = Any()

        /**
         * How long the app must have stayed away before the switch is made. The package manager's change broadcast reaches the system
         * about a second AFTER the write, and only then is the task removed (emulator, Android 15: stop at 46.23, "launcher icon is now
         * DARK" at 46.27, `wm_finish_activity ... disabled-package` at 47.26, task removed at 48.24). Someone who pressed Home and came
         * straight back during that second was thrown out of the app. So the switch waits this long after the stop, and any of the app's
         * activities starting ([watchActivityStarts]) cancels it.
         */
        const val GRACE_MS = 3_000L

        private val POOL = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "app-icon").apply { isDaemon = true } }

        private val SYNC = IconSync(POOL) { delayMs, task -> POOL.schedule(task, delayMs, TimeUnit.MILLISECONDS) }

        /**
         * Called from `MainActivity.onStop` with the entry the setting and the phone's theme want, and whether the activity has handed
         * the user to another activity since it was last in front ([handedOff]). Switches (off the main thread) only when
         * [AppIconPolicy.mayApplyOnStop] says the user has left the app; a stop for any other reason leaves the switch pending for the next
         * one. A phone already on [target] makes no system call here at all ([IconSync.onStop]).
         */
        fun onActivityStopped(activity: Activity, target: Launcher, handedOff: Boolean) {
            val app = activity.applicationContext
            SYNC.onStop(target, ActivityStop(activity, handedOff), { PackageLauncherComponents(app) }) {
                // Re-checked when the grace is over, with nothing of the activity kept: no work took a hold, no call came in.
                !IconSwitchHold.held && !callIsGoing(app)
            }
        }

        /**
         * Called once from `GalleryApp.onCreate`: from then on EVERY activity of the app starting drops a switch that waits out its grace
         * ([DropPendingSwitchOnStart]). Not only MainActivity: `OpenWithActivity` is started by another app (a photo opened from a file
         * manager, in a task of its own that lands on top of the gallery's task), and the timer would otherwise run under it and remove
         * that task with the photo open in it.
         */
        fun watchActivityStarts(app: Application) = app.registerActivityLifecycleCallbacks(DropPendingSwitchOnStart(::cancelPendingSwitch))

        /** The app is in front again: a switch waiting out its grace is dropped; the next real leave asks again. */
        fun cancelPendingSwitch() = SYNC.cancelPending()
    }
}

/** Calls [cancel] whenever any activity of the app starts; nothing else in the activities' lifecycle matters to a pending switch. */
internal class DropPendingSwitchOnStart(private val cancel: () -> Unit) : Application.ActivityLifecycleCallbacks {
    override fun onActivityStarted(activity: Activity) = cancel()

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** Ringing, in a call or in a VoIP call: the audio mode is not NORMAL. No permission needed. Unknown counts as "in a call" (no switch). */
internal fun callIsGoing(context: Context): Boolean = try {
    context.getSystemService(AudioManager::class.java)?.mode?.let { it != AudioManager.MODE_NORMAL } ?: true
} catch (e: RuntimeException) {
    Log.w("AppIconSwitcher", "callIsGoing: could not read the audio mode", e)
    true
}

/** The facts of one MainActivity stop, each read from the system only when the policy asks for it. */
internal class ActivityStop(private val activity: Activity, override val handedOff: Boolean) : StopFacts {
    override val changingConfigurations: Boolean get() = activity.isChangingConfigurations
    override val finishing: Boolean get() = activity.isFinishing
    override val held: Boolean get() = IconSwitchHold.held
    override val interactive: Boolean get() = activity.getSystemService(PowerManager::class.java)?.isInteractive ?: false

    override val inCall: Boolean get() = callIsGoing(activity)

    /** Whether the activity on top of this activity's task is the activity itself; false when it cannot be told (then nothing is switched). */
    override val taskTopIsMainActivity: Boolean get() = try {
        val task = activity.getSystemService(ActivityManager::class.java)?.appTasks?.firstOrNull { it.taskInfo?.taskId == activity.taskId }
        AppIconPolicy.isMainActivityOnTop(task?.taskInfo?.topActivity?.className, activity.javaClass.name)
    } catch (e: RuntimeException) {
        Log.w(TAG, "taskTopIsMainActivity: could not read the task", e)
        false
    }

    private companion object {
        const val TAG = "AppIconSwitcher"
    }
}

/**
 * Runs the switches one after another on [executor] and remembers the entry the last successful one left, so the app leaving the screen
 * a hundred times in a day makes the package manager calls once, not a hundred times. A failed run is not remembered: the next stop tries again.
 * A switch the policy allowed is not made at once: [later] runs it after [AppIconSwitcher.GRACE_MS], unless the app came back ([cancelPending]).
 */
internal class IconSync(private val executor: Executor, private val later: (delayMs: Long, task: Runnable) -> Unit) {
    @Volatile
    private var settled: Launcher? = null

    /** Bumped by [cancelPending]: a switch waiting out its grace runs only if this is still what it was when the stop happened. */
    private val generation = AtomicInteger()

    /** The app is in front again. Whatever waits out its grace is dropped. */
    fun cancelPending() {
        generation.incrementAndGet()
    }

    /**
     * The decision at a stop. A phone whose entry is already [target] (settled by an earlier switch in this process) returns at once and
     * reads nothing from the system. Otherwise the policy is asked, and only a yes schedules a switch, [AppIconSwitcher.GRACE_MS] from now.
     * When that time is up it is made only if nothing brought the app back in the meantime and [stillOk] (no hold, no call) says so.
     * True when a switch was scheduled.
     */
    fun onStop(target: Launcher, facts: StopFacts, components: () -> LauncherComponents, stillOk: () -> Boolean): Boolean {
        if (settled == target) return false
        if (!AppIconPolicy.mayApplyOnStop(facts)) return false
        val asked = generation.get()
        val phone = components()
        // The same question twice: when the grace is over, and again on the switch thread right before the write ([request]), because
        // the app can come back or take a hold in the time the task waits in the queue.
        val stillWanted = { generation.get() == asked && stillOk() }
        later(AppIconSwitcher.GRACE_MS) { if (stillWanted()) request(target, phone, stillWanted) }
        return true
    }

    fun request(target: Launcher, components: LauncherComponents, stillWanted: () -> Boolean = { true }) {
        // Checked inside the task, in order: a request that was queued behind another one sees what that one did.
        executor.execute {
            if (settled == target) return@execute
            val outcome = AppIconSwitcher(components).apply(target, stillWanted)
            // A cancelled one wrote nothing: it settles nothing, so the next real leave asks again.
            if (outcome == AppIconSwitcher.Outcome.SWITCHED || outcome == AppIconSwitcher.Outcome.UNCHANGED) settled = target
        }
    }
}

/** One change the switcher asks the package manager for: [launcher]'s entry gets [state] with [flags]. */
internal class ComponentChange(val launcher: Launcher, val state: Int, val flags: Int)

/** The package manager's calls the switch makes, so their order, their number and their flags can be tested without a phone. */
internal interface ComponentPort {
    fun enabledSetting(launcher: Launcher): Int

    fun setEnabledSetting(launcher: Launcher, state: Int, flags: Int)

    /** All of [changes] in ONE call (API 33 and later): one package-changed broadcast instead of one per entry. */
    fun setEnabledSettings(changes: List<ComponentChange>)
}

/** The real package manager. */
internal class AndroidComponentPort(private val context: Context) : ComponentPort {
    private fun component(launcher: Launcher) = ComponentName(context, launcher.alias)

    override fun enabledSetting(launcher: Launcher): Int = context.packageManager.getComponentEnabledSetting(component(launcher))

    override fun setEnabledSetting(launcher: Launcher, state: Int, flags: Int) {
        context.packageManager.setComponentEnabledSetting(component(launcher), state, flags)
    }

    override fun setEnabledSettings(changes: List<ComponentChange>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.setComponentEnabledSettings(
                changes.map { PackageManager.ComponentEnabledSetting(component(it.launcher), it.state, it.flags) },
            )
        } else {
            changes.forEach { setEnabledSetting(it.launcher, it.state, it.flags) }
        }
    }
}

/**
 * The package manager's view of the two entries. [sdk] is the phone's API level: from 33 on, a switch that needs both changes is ONE call
 * (one change broadcast, and no moment between the two writes); on 30 to 32 it is two calls, the enable first, so the app is never
 * without an entry. Every write says DONT_KILL_APP: the app keeps running, and the entry that started this task changes under it.
 */
internal class PackageLauncherComponents(private val port: ComponentPort, private val sdk: Int) : LauncherComponents {
    constructor(context: Context) : this(AndroidComponentPort(context), Build.VERSION.SDK_INT)

    override fun isEnabled(launcher: Launcher): Boolean = enabledFrom(port.enabledSetting(launcher), launcher.enabledInManifest)

    override fun setEnabled(launcher: Launcher, enabled: Boolean) {
        port.setEnabledSetting(launcher, stateOf(enabled), FLAGS)
    }

    override fun setAll(changes: List<Pair<Launcher, Boolean>>) {
        if (changes.size > 1 && batches) {
            port.setEnabledSettings(changes.map { (launcher, enabled) -> ComponentChange(launcher, stateOf(enabled), FLAGS) })
        } else {
            super.setAll(changes)
        }
    }

    private val batches: Boolean get() = sdk >= Build.VERSION_CODES.TIRAMISU

    companion object {
        /** DONT_KILL_APP on every write (a test fails on any other value, and on a write that does not pass it on). */
        const val FLAGS = PackageManager.DONT_KILL_APP

        private fun stateOf(enabled: Boolean) =
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        /** `getComponentEnabledSetting` answers DEFAULT until something is written: that means "what the manifest says". */
        fun enabledFrom(setting: Int, enabledInManifest: Boolean): Boolean = when (setting) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED,
            -> false
            else -> enabledInManifest
        }
    }
}
