package com.markfoundry.gallery.icon

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.markfoundry.gallery.log.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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

        /** One process-wide lock: two runs (a quick change of the setting, a theme change at the same time) never interleave their calls. */
        private val LOCK = Any()

        /** The switch on the IO dispatcher, for the app's start, a theme change while it runs, and a change of the setting. */
        suspend fun sync(context: Context, target: Launcher): Outcome {
            val appContext = context.applicationContext
            return withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                AppIconSwitcher(PackageLauncherComponents(appContext)).apply(target)
            }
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
