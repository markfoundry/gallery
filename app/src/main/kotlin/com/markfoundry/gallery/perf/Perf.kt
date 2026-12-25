package com.markfoundry.gallery.perf

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.markfoundry.gallery.settings.DurableJson
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The phone-friendliness layer every heavy scan goes through (docs/EFFICIENCY.md): one gate so scans never stack, one
 * pacer per scan that sleeps to the CPU budget and pauses for heat, memory and battery, and the status line Settings shows.
 *
 * ```
 * Perf.acquire(job)?.use { lease ->                       // one scan at a time (null: waited too long, try later)
 *     withContext(ScanThreads.dispatcher) {            // background priority
 *         val pacing = Perf.pacing(job) { lease.shouldYield() || stopped }
 *         scanner.run(pacing = pacing)                 // pacing.between() after every photo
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

    /** An automatic scan queued behind another gives up after this long and is retried later (WorkManager). */
    const val AUTOMATIC_WAIT_MS = 5 * 60_000L

    val gate = ScanGate()

    private lateinit var app: Application
    private var ready = false

    /** False until `Application.onCreate` ran (previews and plain unit tests). */
    val isReady: Boolean get() = ready
    private val started = AtomicInteger(0)

    @Volatile private var lastInputMs = 0L
    private val thermal by lazy { ThermalMonitor(app) }
    val memory: MemoryGuard by lazy { MemoryGuard(app) }
    private val power by lazy { app.getSystemService(PowerManager::class.java) }
    private val stateFile by lazy { File(app.noBackupFilesDir, "perf/scan-state.json") }

    /** What every scan is doing, by name, for the Settings lines. */
    val status: ScanStatusHub by lazy {
        ScanStatusHub(
            saved = try {
                stateFile.takeIf { it.isFile }?.readText().let(ScanStateCodec::decode)
            } catch (_: Exception) {
                null
            },
            persist = ::saveState,
            clock = System::currentTimeMillis,
        )
    }

    private var cached: DeviceState? = null
    private var cachedAt = 0L

    /** Called once from `Application.onCreate`: counts visible activities, nothing else. */
    fun init(application: Application) {
        app = application
        ready = true
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started.incrementAndGet()
            }

            override fun onActivityStopped(activity: Activity) {
                started.decrementAndGet()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /** From `MainActivity.dispatchTouchEvent`: a finger is on the app. Allocation-free. */
    fun noteInput() {
        lastInputMs = SystemClock.elapsedRealtime()
    }

    /** From `Application.onTrimMemory`. */
    fun onTrim(level: Int) {
        if (ready) memory.onTrim(level)
    }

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
        val fresh = DeviceState(
            thermalStatus = thermal.status,
            memory = try {
                memory.pressure()
            } catch (e: Exception) {
                Log.w(TAG, "deviceState: memory not readable", e)
                MemoryPressure.NONE
            },
            batterySaver = power.isPowerSaveMode,
            batteryPercent = percent,
            charging = plugged,
            appVisible = started.get() > 0,
            userInteracting = interacting,
        )
        cached = fresh
        cachedAt = now
        return fresh
    }

    /**
     * The gate for [job]: a manual or screen scan waits as long as it takes (its status line says who it waits for); an
     * automatic one gives up after [AUTOMATIC_WAIT_MS] and returns null, so a WorkManager pass does not sit on a job slot.
     * Close the lease when the scan ends or yields.
     */
    suspend fun acquire(job: ScanJob): ScanGate.Lease? {
        gate.tryAcquire(job)?.let { return it }
        if (!ready) return gate.acquire(job)
        status.report(job.name, ScanCondition.Waiting(gate.state.value.holder?.name ?: "Another scan"))
        val lease = if (job.priority == JobPriority.AUTOMATIC) withTimeoutOrNull(AUTOMATIC_WAIT_MS) { gate.acquire(job) } else gate.acquire(job)
        if (lease == null) status.clear(job.name) else status.report(job.name, ScanCondition.Running)
        return lease
    }

    /** A pacer for [job] that stops when [shouldStop] says so. Start it right before the first photo. */
    fun pacing(job: ScanJob, shouldStop: () -> Boolean): Pacing {
        if (!ready) return Pacing.NONE
        return ScanPacer(
            job = job,
            state = ::deviceState,
            now = SystemClock::elapsedRealtime,
            cpuMs = Process::getElapsedCpuTime,
            sleep = { ms ->
                try {
                    Thread.sleep(ms)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            },
            shouldStop = shouldStop,
            report = { c, backoff -> status.report(job.name, c, backoff) },
            backoff = Backoff(startMs = status.resumeBackoffMs() ?: 5_000L),
        ).also { it.begin() }
    }

    /** The scan of [job] ended or paused for good: nothing to say about it any more. */
    fun finished(job: ScanJob) {
        if (ready) status.clear(job.name)
    }

    private fun saveState(p: SavedPause?) {
        try {
            stateFile.parentFile?.mkdirs()
            if (p == null) stateFile.delete() else DurableJson.write(stateFile, ScanStateCodec.encode(p))
        } catch (e: Exception) {
            Log.w(TAG, "saveState: not saved", e)
        }
    }
}
