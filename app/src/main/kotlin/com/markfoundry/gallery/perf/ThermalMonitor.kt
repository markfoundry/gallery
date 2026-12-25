package com.markfoundry.gallery.perf

import android.content.Context
import android.os.PowerManager
import android.util.Log

/**
 * The phone's thermal status (`PowerManager.THERMAL_STATUS_*`, 0 none to 6 shutdown), kept up to date by Android's
 * listener so reading it costs nothing. Registered once, on first use (not at app start). [ScanBudget] pauses scans at
 * MODERATE and slows them at LIGHT.
 */
class ThermalMonitor(context: Context) {
    @Volatile
    var status: Int = Thermal.NONE
        private set

    init {
        try {
            val power = context.getSystemService(PowerManager::class.java)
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
    }
}
