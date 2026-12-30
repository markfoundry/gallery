package com.markfoundry.gallery.ui.cloudlib

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The saved copies past their time go when the app comes to the front (docs/CLOUD_BACKUP.md 13.10), not only when its process starts: a process that
 * lives for days would otherwise keep a copy past its day until the next visit of the library. Every activity of the app starting counts (the main
 * screen, Open with, the picker another app asks for), so "removed by the next time you open the app" holds by any way in. Nothing runs in the
 * background for it, and nothing is throttled here: the engine's sweep ([CloudCaches.sweepNow]) runs on a thread of its own, one at a time, and
 * drops a call while one runs. It is asked off the main thread.
 */
object ForegroundSweep {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** From the app's start: every activity starting from now on sweeps. */
    fun watch(app: Application) = app.registerActivityLifecycleCallbacks(OnActivityStart { onForeground(app) })

    /** The app came to the front: the engine's sweep, asked off the main thread. */
    fun onForeground(context: Context) {
        val app = context.applicationContext
        run { CloudCaches.sweepNow(app) }
        // The share copies over a day old go too (a send from the Cloud library can be hundreds of MB: it does not wait for the next share).
        run { CloudSendFiles.cleanShared(File(app.cacheDir, CloudSendFiles.SHARE_DIR), System.currentTimeMillis()) }
    }

    /** [work] on an I/O thread. */
    fun run(work: () -> Unit) {
        scope.launch { work() }
    }
}

/** Calls [started] whenever an activity of the app starts; nothing else in the activities' lifecycle matters to the sweep. */
internal class OnActivityStart(private val started: () -> Unit) : Application.ActivityLifecycleCallbacks {
    override fun onActivityStarted(activity: Activity) = started()

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
