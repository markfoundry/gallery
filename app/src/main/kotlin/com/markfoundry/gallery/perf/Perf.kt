package com.markfoundry.gallery.perf

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import com.markfoundry.gallery.log.Log
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.Window
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The phone-friendliness layer every heavy scan goes through (docs/EFFICIENCY.md): one gate so scans never stack, one
 * pacer per scan that sleeps to the CPU budget and pauses for heat, memory and battery, and the status line Settings shows.
 *
 * ```
 * Perf.gated(job, busy = { Outcome.STOPPED }) { run ->        // one scan at a time; releases everything, whatever happens
 *     withContext(ScanThreads.dispatcher) {                  // background priority; never call Perf.gated from it
 *         val pacing = run.pacing { run.shouldYield() || stopped }
 *         scanner.run(pacing = pacing)                       // pacing.between() after every unit of work
 *     }
 * }
 * ```
 * [init] runs from `GalleryApp.onCreate` and only registers cheap callbacks; the thermal listener and the saved pause
 * are set up on the first scan.
 */
object Perf {
    private const val TAG = "Perf"

    /** A finger on the app counts as "using it" for this long after the last touch (a fling outlives the finger). */
    private const val INTERACTING_MS = 2_500L

    /** A cached battery and memory reading is good for this long (they are IPCs; a scan asks once per photo). */
    private const val SAMPLE_MS = 1_500L

    private lateinit var app: Application
    private var ready = false

    /** False until `Application.onCreate` ran (previews and plain unit tests). */
    val isReady: Boolean get() = ready
    private val started = AtomicInteger(0)

    /** A screen of the app is showing now (an activity between onStart and onStop). */
    val appVisible: Boolean get() = started.get() > 0

    @Volatile private var lastInputMs = 0L
    private val thermal by lazy { ThermalMonitor(app) }
    private val memoryLazy = lazy { MemoryGuard(app) }
    val memory: MemoryGuard get() = memoryLazy.value
    private val power by lazy { app.getSystemService(PowerManager::class.java) }
    private val stateFile by lazy { File(app.noBackupFilesDir, "perf/scan-state.json") }

    /** The runner behind [gated] and [paced], for wiring that keeps its own locks (Smart search's [com.markfoundry.gallery.ml.smart.SmartPassControl]). */
    internal val runner: ScanRunner by lazy {
        ScanRunner(
            gate = ScanGate(),
            // The file is read only when a scan needs it (never while a screen shows the lines on the main thread).
            status = ScanStatusHub(
                loadSaved = {
                    try {
                        if (ready) stateFile.takeIf { it.isFile }?.readText().let(ScanStateCodec::decode) else null
                    } catch (_: Exception) {
                        null
                    }
                },
                persist = ::saveState,
                clock = System::currentTimeMillis,
            ),
            pacingFactory = ::makePacing,
        )
    }

    val gate: ScanGate get() = runner.gate

    /** What every scan is doing, by name, for the Settings lines. */
    val status: ScanStatusHub get() = runner.status

    private var cached: DeviceState? = null
    @Volatile private var memoryReadFailing = false
    private var cachedAt = 0L

    /** Called once from `Application.onCreate`: counts visible activities and hears touches; nothing else. */
    fun init(application: Application) {
        app = application
        ready = true
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                TouchListener.install(activity.window)
            }

            override fun onActivityStarted(activity: Activity) {
                started.incrementAndGet()
                // The user is back: a memory trim from before says nothing about now.
                if (memoryLazy.isInitialized()) memory.resetTrims()
            }

            override fun onActivityStopped(activity: Activity) {
                started.decrementAndGet()
            }

            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /**
     * A finger is on the app. Allocation-free. Heard through a wrapper around the activity window's callback
     * ([TouchListener]); a Dialog, a bottom sheet or a popup has a window of its own that is not heard (docs/EFFICIENCY.md).
     */
    fun noteInput() {
        lastInputMs = SystemClock.elapsedRealtime()
    }

    /**
     * Registers [release] to run when memory is short or the app leaves the screen (see [MemoryGuard.onShortage]); nothing
     * before [init] (unit tests). Register once per process (a companion's pool), never per scan: a registration is kept.
     */
    fun onShortage(release: () -> Unit) {
        if (ready) memory.onShortage(release)
    }

    /** From `Application.onTrimMemory`. */
    fun onTrim(level: Int) {
        if (ready) memory.onTrim(level)
    }

    /** The memory numbers of the last reading ([MemoryPolicy.describe]), [MemoryPolicy.UNREADABLE] when the last read failed, or null when none was taken (nothing has asked for memory yet, or a plain unit test). */
    fun memoryNumbers(): String? = if (ready && memoryLazy.isInitialized()) MemoryPolicy.describeLast(memory.lastSample, memory.lastTrim, memoryReadFailing) else null

    /** The phone as the budget needs it. Battery and memory readings are cached for [SAMPLE_MS]; touch is always fresh. */
    @Synchronized
    fun deviceState(): DeviceState {
        val now = SystemClock.elapsedRealtime()
        val interacting = now - lastInputMs < INTERACTING_MS
        val base = cached
        if (base != null && now - cachedAt < SAMPLE_MS) return base.copy(appVisible = started.get() > 0, userInteracting = interacting)
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
        val percent = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }?.let { it * 100 / scale } ?: 100
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val reading = try {
            memory.read().also { memoryReadFailing = false }
        } catch (e: Exception) {
            // The stack once per failing stretch, not once per sample (one every 1.5 s for as long as the phone cannot be read).
            if (!memoryReadFailing) Log.w(TAG, "deviceState: memory not readable", e)
            memoryReadFailing = true
            memory.unreadable()
        }
        val fresh = DeviceState(
            thermalStatus = thermal.status,
            thermalHeadroom = thermal.headroom(now),
            batterySaver = power.isPowerSaveMode,
            batteryPercent = percent,
            charging = plugged,
            appVisible = started.get() > 0,
            userInteracting = interacting,
        ).withMemory(reading)
        cached = fresh
        cachedAt = now
        return fresh
    }

    /**
     * The pause [job] is in right now by the phone's own state (hot, low memory, battery saver, a low battery), or null. For a card
     * that is opened while work is queued and has no line to show, because the lines live in memory and the process was restarted.
     */
    fun pauseNow(job: ScanJob): ScanCondition.Paused? = if (ready) ScanBudget.pauseNow(deviceState(), job) else null

    /**
     * Runs [body] holding the gate for [job] (see [ScanRunner.gated]); an automatic job that cannot get it within
     * [waitMs] returns [busy]. Must not be called on [ScanThreads.dispatcher] (the scan thread: a wait there would
     * block the scan that holds the gate).
     */
    suspend fun <R> gated(
        job: ScanJob,
        waitMs: Long? = ScanRunner.BY_PRIORITY,
        busy: () -> R,
        enter: suspend () -> Boolean = { true },
        leave: suspend () -> Unit = {},
        body: suspend (ScanRunner.Run) -> R,
    ): R = runner.gated(job, waitMs, busy, enter, leave, body)

    /** For a scan that needs no gate but obeys the budget (Places). Blocking; call it off the main thread. */
    fun <R> paced(job: ScanJob, shouldStop: () -> Boolean, body: (Pacing) -> R): R = runner.paced(job, shouldStop, body)

    private fun makePacing(job: ScanJob, owner: Any, shouldStop: () -> Boolean): Pacing {
        if (!ready) return Pacing.NONE
        return GuardedPacing(paceOf(job, owner, shouldStop)) {
            // [Pacing.between] sleeps: on the main thread it would freeze the screen, so that is a bug to fail on at once.
            check(Looper.myLooper() != Looper.getMainLooper()) { "Pacing.between: called on the main thread, where it would sleep" }
        }
    }

    private fun paceOf(job: ScanJob, owner: Any, shouldStop: () -> Boolean): Pacing {
        // An interrupt (the executor is shutting down) ends this pass. The thread's flag is not set again: that would make
        // the next sleep on the thread (the next pass) return at once; this pacer remembers it instead.
        val interrupted = AtomicBoolean(false)
        return ScanPacer(
            job = job,
            state = ::deviceState,
            now = SystemClock::elapsedRealtime,
            cpuMs = Process::getElapsedCpuTime,
            sleep = { ms ->
                try {
                    Thread.sleep(ms)
                } catch (_: InterruptedException) {
                    interrupted.set(true)
                }
            },
            shouldStop = { interrupted.get() || shouldStop() },
            report = { c, backoff -> status.report(job.name, c, backoff, owner) },
            backoff = Backoff(startMs = status.resumeBackoffMs() ?: 5_000L),
        ).also { it.begin() }
    }

    private fun saveState(p: SavedPause?) {
        if (!ready) return
        try {
            stateFile.parentFile?.mkdirs()
            if (p == null) stateFile.delete() else DurableJson.write(stateFile, ScanStateCodec.encode(p))
        } catch (e: Exception) {
            Log.w(TAG, "saveState: not saved", e)
        }
    }
}

/**
 * Hears every touch on an activity's window, wrapping the window's callback, so the app needs no override in its
 * activities. A window of its own (Dialog, ModalBottomSheet, Popup) is not covered.
 */
internal class TouchListener private constructor(private val base: Window.Callback) : Window.Callback by base {
    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        Perf.noteInput()
        return base.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        Perf.noteInput()
        return base.dispatchKeyEvent(event)
    }

    // Class delegation does not forward interface members that have a default body, so these two are written out.
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) =
        base.onProvideKeyboardShortcuts(data, menu, deviceId)

    override fun onPointerCaptureChanged(hasCapture: Boolean) = base.onPointerCaptureChanged(hasCapture)

    companion object {
        fun install(window: Window) {
            val current = window.callback ?: return
            if (current !is TouchListener) window.callback = TouchListener(current)
        }
    }
}
