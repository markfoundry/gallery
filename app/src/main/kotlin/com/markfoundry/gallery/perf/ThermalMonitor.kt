package com.markfoundry.gallery.perf

import android.content.Context
import android.os.PowerManager
import com.markfoundry.gallery.log.Log

/**
 * The phone's thermal status (`PowerManager.THERMAL_STATUS_*`, 0 none to 6 shutdown), kept up to date by Android's
 * listener so reading it costs nothing. Registered once, on first use (not at app start). [ScanBudget] pauses scans at
 * MODERATE and slows them at LIGHT.
 */
class ThermalMonitor(context: Context) {
    @Volatile
    var status: Int = Thermal.NONE
        private set

    private val power: PowerManager? = context.getSystemService(PowerManager::class.java)
    private var headroomAt = Long.MIN_VALUE
    private var lastHeadroom = Float.NaN

    /**
     * `PowerManager.getThermalHeadroom(10)`: how close the phone is to throttling, 1.0 being the line; NaN when it cannot
     * say. Android asks for at most one call a second; this asks at most every [HEADROOM_EVERY_MS].
     */
    @Synchronized
    fun headroom(nowMs: Long): Float {
        if (nowMs - headroomAt < HEADROOM_EVERY_MS) return lastHeadroom
        headroomAt = nowMs
        lastHeadroom = try {
            power?.getThermalHeadroom(FORECAST_SECONDS) ?: Float.NaN
        } catch (_: Exception) {
            Float.NaN
        }
        return lastHeadroom
    }

    init {
        try {
            val power = this.power ?: throw IllegalStateException("no PowerManager")
            status = power.currentThermalStatus
            // The listener only stores an int, so it runs right on the binder thread that calls it.
            power.addThermalStatusListener({ it.run() }) { s ->
                status = s
                Log.i(TAG, "thermal status $s")
            }
        } catch (e: Exception) {
            Log.w(TAG, "init: no thermal status on this phone", e)
        }
    }

    private companion object {
        const val TAG = "ThermalMonitor"
        const val HEADROOM_EVERY_MS = 10_000L
        const val FORECAST_SECONDS = 10
    }
}
