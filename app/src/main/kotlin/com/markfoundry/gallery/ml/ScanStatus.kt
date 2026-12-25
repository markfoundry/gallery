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

    /**
     * A pass that yielded (another scan, a hot or low phone, the system's time limit) is tried again after this many
     * minutes, then 2x, 3x ... (linear): the checkpoint makes a retry cheap and a yield is not a failure to back away from.
     * Not for work that needs an idle phone: WorkManager refuses a back-off on those (it throws when the request is built),
     * so the daily pass ends normally and a one-time catch-up pass ([UNIQUE_CATCH_UP], no idle constraint) goes on instead.
     */
    const val RETRY_MINUTES = 2L

    /**
     * The two face models are closed when a pass that waits in the process has been paused this long (the check is made at
     * the start of each pause round, 5, 10, 20, 40 s, so in practice at about 75 s), and opened again when it goes on.
     * An automatic pass does not wait: it ends at once and its models are closed with it.
     */
    const val MODEL_IDLE_MS = 45_000L

    /** Models opened less than this long ago are not closed for a memory blip: no close and reopen every few seconds. */
    const val MODEL_MIN_OPEN_MS = 60_000L
    const val UNIQUE_BACKGROUND = "people-scan"
    const val UNIQUE_NOW = "people-scan-now"
    const val UNIQUE_CATCH_UP = "people-scan-catchup"

    /** Overnight work: on the charger (unless the user turned that off), battery not low, phone idle. */
    fun background(onlyWhileCharging: Boolean) = ScanConstraints(requiresCharging = onlyWhileCharging, requiresBatteryNotLow = true, requiresDeviceIdle = true)

    /** "Scan now": starts at once, still not on a low battery. */
    fun now() = ScanConstraints(requiresCharging = false, requiresBatteryNotLow = true, requiresDeviceIdle = false)
}

/** SCAN_NOW starts a foreground scan; PAUSE stops a running one; CANCEL drops a "Scan now" that has not started yet. */
enum class BannerAction { SCAN_NOW, PAUSE, CANCEL }

/** The People grid's progress banner (DESIGN 5.24). */
data class ScanBannerModel(val title: String, val body: String, val action: BannerAction, val fraction: Float)

object ScanBanner {
    /**
     * Null when there is nothing to say (scan complete, no photos, People off, or a state the screen shows
     * as a full page instead: models missing or failed). [running] comes from WorkManager; [waiting] is a
     * "Scan now" that is queued but not running (it waits while the battery is low).
     */
    fun of(
        p: ScanProgress,
        running: Boolean,
        onlyWhileCharging: Boolean,
        locale: Locale = Locale.getDefault(),
        waiting: Boolean = false,
    ): ScanBannerModel? {
        if (p.phase in setOf(ScanPhase.NOT_ENABLED, ScanPhase.NO_ACCESS, ScanPhase.MODEL_MISSING, ScanPhase.MODEL_FAILED)) return null
        if (p.total <= 0 || p.complete) return null
        val nf = NumberFormat.getIntegerInstance(locale)
        val done = nf.format(p.done)
        val total = nf.format(p.total)
        val fraction = (p.done.toFloat() / p.total).coerceIn(0f, 1f)
        return when {
            running && p.manual -> ScanBannerModel("Scanning $done of $total", "Scanning now. You can keep using the app.", BannerAction.PAUSE, fraction)
            waiting && !running -> ScanBannerModel("Scanning $done of $total", "Starting. Scan now waits while the battery is low.", BannerAction.CANCEL, fraction)
            // Background passes wait for an idle phone as well as the charger (ScanPolicy.background): the copy says both.
            running || p.done == 0 -> ScanBannerModel(
                "Scanning $done of $total",
                if (onlyWhileCharging) "Runs on this phone while it charges and is not in use." else "Runs on this phone while it is not in use.",
                BannerAction.SCAN_NOW, fraction,
            )
            else -> ScanBannerModel(
                "Paused at $done of $total",
                if (onlyWhileCharging) "Continues when the phone is charging and not in use." else "Continues when the phone is not in use.",
                BannerAction.SCAN_NOW, fraction,
            )
        }
    }
}

/**
 * The notification of a "Scan now" (owner decision 10). Counts only: it never names a person or shows a face, so it
 * is safe on the lock screen. [total] 0 = not counted yet (an indeterminate bar).
 */
data class ScanNotice(val title: String, val text: String, val done: Int, val total: Int) {
    val indeterminate: Boolean get() = total <= 0
}

object ScanNotices {
    const val CHANNEL_NAME = "People scan"
    const val CHANNEL_DESCRIPTION = "Progress of a People scan you started. Shown only while it runs."
    const val PAUSE = "Pause"
    const val TITLE = "Looking through your photos"

    fun of(p: ScanProgress, locale: Locale = Locale.getDefault()): ScanNotice {
        if (p.total <= 0) return ScanNotice(TITLE, "Getting ready", 0, 0)
        val nf = NumberFormat.getIntegerInstance(locale)
        val done = p.done.coerceIn(0, p.total)
        return ScanNotice(TITLE, "${nf.format(done)} of ${nf.format(p.total)} photos", done, p.total)
    }
}
