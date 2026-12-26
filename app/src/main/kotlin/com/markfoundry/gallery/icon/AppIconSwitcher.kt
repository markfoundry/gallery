package com.markfoundry.gallery.icon

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import com.markfoundry.gallery.log.Log
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** What the switcher needs from the package manager, so the order of its calls can be tested. */
interface LauncherComponents {
    /** Whether the entry is enabled now. A component that was never switched reports its manifest default, never "default". */
    fun isEnabled(launcher: Launcher): Boolean

    fun setEnabled(launcher: Launcher, enabled: Boolean)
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
                if (!targetOn) components.setEnabled(target, true)
                if (otherOn) components.setEnabled(target.other, false)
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
         * Called from `MainActivity.onStop` with the entry the setting and the phone's theme want. Switches (off the main thread) only when
         * [AppIconPolicy.mayApplyOnStop] says the user has left the app; a stop for any other reason leaves the switch pending for the next one.
         */
        fun onActivityStopped(activity: Activity, target: Launcher) {
            val interactive = activity.getSystemService(PowerManager::class.java)?.isInteractive ?: false
            val topIsMain = taskTopIs(activity)
            if (!AppIconPolicy.mayApplyOnStop(activity.isFinishing, activity.isChangingConfigurations, interactive, topIsMain)) return
            SYNC.request(target, PackageLauncherComponents(activity.applicationContext))
        }

        /** Whether the activity on top of this activity's task is the activity itself; false when it cannot be told (then nothing is switched). */
        private fun taskTopIs(activity: Activity): Boolean = try {
            val task = activity.getSystemService(ActivityManager::class.java)?.appTasks?.firstOrNull { it.taskInfo?.taskId == activity.taskId }
            task?.taskInfo?.topActivity?.className == activity.javaClass.name
        } catch (e: RuntimeException) {
            Log.w(TAG, "taskTopIs: could not read the task", e)
            false
        }
    }
}

/**
 * Runs the switches one after another on [executor] and remembers the entry the last successful one left, so the app leaving the screen
 * a hundred times in a day makes the package manager calls once, not a hundred times. A failed run is not remembered: the next stop tries again.
 */
internal class IconSync(private val executor: Executor) {
    @Volatile
    private var settled: Launcher? = null

    fun request(target: Launcher, components: LauncherComponents) {
        // Checked inside the task, in order: a request that was queued behind another one sees what that one did.
        executor.execute {
            if (settled != target && AppIconSwitcher(components).apply(target) != AppIconSwitcher.Outcome.FAILED) settled = target
        }
    }
}

/** The package manager's view of the two entries. */
internal class PackageLauncherComponents(private val context: Context) : LauncherComponents {
    private fun component(launcher: Launcher) = ComponentName(context, launcher.alias)

    override fun isEnabled(launcher: Launcher): Boolean =
        enabledFrom(context.packageManager.getComponentEnabledSetting(component(launcher)), launcher.enabledInManifest)

    override fun setEnabled(launcher: Launcher, enabled: Boolean) {
        val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        // DONT_KILL_APP: the app keeps running, and the entry that started this task changes under it.
        context.packageManager.setComponentEnabledSetting(component(launcher), state, PackageManager.DONT_KILL_APP)
    }

    companion object {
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
