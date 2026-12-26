package com.markfoundry.gallery.icon

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import com.markfoundry.gallery.log.Log
import java.util.concurrent.Executor
import java.util.concurrent.Executors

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
    enum class Outcome { UNCHANGED, SWITCHED, FAILED }

    fun apply(target: Launcher): Outcome {
        synchronized(LOCK) {
            try {
                val targetOn = components.isEnabled(target)
                val otherOn = components.isEnabled(target.other)
                if (targetOn && !otherOn) return Outcome.UNCHANGED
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

        private val SYNC = IconSync(Executors.newSingleThreadExecutor { r -> Thread(r, "app-icon").apply { isDaemon = true } })

        /**
         * Called from `MainActivity.onStop` with the entry the setting and the phone's theme want, and whether the activity has handed
         * the user to another activity since it was last in front ([handedOff]). Switches (off the main thread) only when
         * [AppIconPolicy.mayApplyOnStop] says the user has left the app; a stop for any other reason leaves the switch pending for the next
         * one. A phone already on [target] makes no system call here at all ([IconSync.onStop]).
         */
        fun onActivityStopped(activity: Activity, target: Launcher, handedOff: Boolean) {
            SYNC.onStop(target, ActivityStop(activity, handedOff)) { PackageLauncherComponents(activity.applicationContext) }
        }
    }
}

/** The facts of one MainActivity stop, each read from the system only when the policy asks for it. */
internal class ActivityStop(private val activity: Activity, override val handedOff: Boolean) : StopFacts {
    override val changingConfigurations: Boolean get() = activity.isChangingConfigurations
    override val finishing: Boolean get() = activity.isFinishing
    override val held: Boolean get() = IconSwitchHold.held
    override val interactive: Boolean get() = activity.getSystemService(PowerManager::class.java)?.isInteractive ?: false

    /** Ringing, in a call or in a VoIP call: the audio mode is not NORMAL. No permission needed. Unknown counts as "in a call" (no switch). */
    override val inCall: Boolean get() = try {
        activity.getSystemService(AudioManager::class.java)?.mode?.let { it != AudioManager.MODE_NORMAL } ?: true
    } catch (e: RuntimeException) {
        Log.w(TAG, "inCall: could not read the audio mode", e)
        true
    }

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
 */
internal class IconSync(private val executor: Executor) {
    @Volatile
    private var settled: Launcher? = null

    /**
     * The decision at a stop. A phone whose entry is already [target] (settled by an earlier switch in this process) returns at once and
     * reads nothing from the system. Otherwise the policy is asked, and only a yes starts a switch. True when a switch was requested.
     */
    fun onStop(target: Launcher, facts: StopFacts, components: () -> LauncherComponents): Boolean {
        if (settled == target) return false
        if (!AppIconPolicy.mayApplyOnStop(facts)) return false
        request(target, components())
        return true
    }

    fun request(target: Launcher, components: LauncherComponents) {
        // Checked inside the task, in order: a request that was queued behind another one sees what that one did.
        executor.execute {
            if (settled != target && AppIconSwitcher(components).apply(target) != AppIconSwitcher.Outcome.FAILED) settled = target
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
