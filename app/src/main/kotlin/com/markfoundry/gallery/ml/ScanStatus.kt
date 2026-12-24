package com.markfoundry.gallery.ml

import java.text.NumberFormat
import java.util.Locale

enum class ScanPhase { IDLE, RUNNING, DONE, NOT_ENABLED, NO_ACCESS, MODEL_MISSING, MODEL_FAILED }

/** Where the scan is. [manual] = started from "Scan now" (no charging or idle wait). */
data class ScanProgress(val phase: ScanPhase, val done: Int = 0, val total: Int = 0, val manual: Boolean = false) {
    val complete: Boolean get() = total > 0 && done >= total

    companion object {
        val IDLE = ScanProgress(ScanPhase.IDLE)
    }
}

/** When background scans may run. Turned into WorkManager constraints by [ScanScheduler]. */
data class ScanConstraints(val requiresCharging: Boolean, val requiresBatteryNotLow: Boolean, val requiresDeviceIdle: Boolean)

object ScanPolicy {
    const val BATCH_SIZE = 200
    /** A merge pass runs after this many batches, and at the end of every pass. */
    const val MERGE_EVERY_BATCHES = 5
    const val PERIOD_HOURS = 24L
    const val UNIQUE_BACKGROUND = "people-scan"
    const val UNIQUE_NOW = "people-scan-now"

    /** Overnight work: on the charger (unless the user turned that off), battery not low, phone idle. */
    fun background(onlyWhileCharging: Boolean) = ScanConstraints(requiresCharging = onlyWhileCharging, requiresBatteryNotLow = true, requiresDeviceIdle = true)

    /** "Scan now": starts at once, still not on a low battery. */
    fun now() = ScanConstraints(requiresCharging = false, requiresBatteryNotLow = true, requiresDeviceIdle = false)
}

enum class BannerAction { SCAN_NOW, PAUSE }

/** The People grid's progress banner (DESIGN 5.24). */
data class ScanBannerModel(val title: String, val body: String, val action: BannerAction, val fraction: Float)

object ScanBanner {
    /**
     * Null when there is nothing to say (scan complete, no photos, People off, or a state the screen shows
     * as a full page instead: models missing or failed). [running] comes from WorkManager.
     */
    fun of(p: ScanProgress, running: Boolean, onlyWhileCharging: Boolean, locale: Locale = Locale.getDefault()): ScanBannerModel? {
        if (p.phase in setOf(ScanPhase.NOT_ENABLED, ScanPhase.NO_ACCESS, ScanPhase.MODEL_MISSING, ScanPhase.MODEL_FAILED)) return null
        if (p.total <= 0 || p.complete) return null
        val nf = NumberFormat.getIntegerInstance(locale)
        val done = nf.format(p.done)
        val total = nf.format(p.total)
        val fraction = (p.done.toFloat() / p.total).coerceIn(0f, 1f)
        return when {
            running && p.manual -> ScanBannerModel("Scanning $done of $total", "Scanning now. You can keep using the app.", BannerAction.PAUSE, fraction)
            running || p.done == 0 -> ScanBannerModel(
                "Scanning $done of $total",
                if (onlyWhileCharging) "Runs on this phone while it charges." else "Runs on this phone in the background.",
                BannerAction.SCAN_NOW, fraction,
            )
            else -> ScanBannerModel(
                "Paused at $done of $total",
                if (onlyWhileCharging) "Continues when charging." else "Continues in the background.",
                BannerAction.SCAN_NOW, fraction,
            )
        }
    }
}
