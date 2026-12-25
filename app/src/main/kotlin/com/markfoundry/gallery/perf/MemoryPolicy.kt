package com.markfoundry.gallery.perf

/**
 * What the phone says about its memory. [thresholdBytes] and [lowMemory] are `ActivityManager.MemoryInfo`'s (the line
 * below which Android starts killing background apps); the swap numbers come from `/proc/meminfo` (zero when absent).
 */
data class MemorySample(
    val totalBytes: Long,
    val availBytes: Long,
    val thresholdBytes: Long,
    val lowMemory: Boolean,
    val swapTotalBytes: Long = 0,
    val swapFreeBytes: Long = 0,
)

/** `/proc/meminfo`, the four numbers this policy reads, in bytes. */
data class ProcMeminfo(val totalBytes: Long, val availBytes: Long, val swapTotalBytes: Long, val swapFreeBytes: Long)

/**
 * Whether a scan should hold back for memory, in one pure function over what Android reports. The owner's S24 was
 * killing other apps with 1.7 GB "available" and swap 93% full: available memory alone does not say it, so swap and
 * the system's trim signals count too.
 */
object MemoryPolicy {
    // ComponentCallbacks2.TRIM_MEMORY_* (copied so this file needs no Android import).
    const val TRIM_RUNNING_MODERATE = 5
    const val TRIM_RUNNING_LOW = 10
    const val TRIM_RUNNING_CRITICAL = 15
    const val TRIM_UI_HIDDEN = 20
    const val TRIM_BACKGROUND = 40
    const val TRIM_MODERATE = 60
    const val TRIM_COMPLETE = 80

    private const val CRITICAL_RAM_SHARE = 0.10
    private const val SWAP_SQUEEZED = 0.85
    private const val SWAP_MIN_BYTES = 512L * 1024 * 1024

    /**
     * CRITICAL: the system's own low-memory flag, less than twice its kill line (or a tenth of the RAM, whichever is
     * more), or a trim signal of RUNNING_LOW or worse. ELEVATED: less than twice that, swap over 85% full (when there
     * is a real swap), or RUNNING_MODERATE. Swap alone never pauses a scan: a phone that lives at 90% swap would
     * otherwise never index anything.
     */
    fun pressure(sample: MemorySample, trimLevel: Int = 0): MemoryPressure {
        val critical = maxOf(sample.thresholdBytes * 2, (sample.totalBytes * CRITICAL_RAM_SHARE).toLong())
        val swapUsed = if (sample.swapTotalBytes >= SWAP_MIN_BYTES) 1.0 - sample.swapFreeBytes.toDouble() / sample.swapTotalBytes else 0.0
        return when {
            sample.lowMemory || sample.availBytes < critical -> MemoryPressure.CRITICAL
            trimLevel >= TRIM_RUNNING_LOW && trimLevel != TRIM_UI_HIDDEN -> MemoryPressure.CRITICAL
            sample.availBytes < critical * 2 || swapUsed > SWAP_SQUEEZED || trimLevel == TRIM_RUNNING_MODERATE -> MemoryPressure.ELEVATED
            else -> MemoryPressure.NONE
        }
    }

    /** MemTotal, MemAvailable and the swap lines of `/proc/meminfo`; null when the first two are missing. */
    fun parseMeminfo(text: String): ProcMeminfo? {
        val kb = HashMap<String, Long>()
        for (line in text.lineSequence()) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val value = line.substring(colon + 1).trim().removeSuffix("kB").trim().toLongOrNull() ?: continue
            kb[line.substring(0, colon).trim()] = value
        }
        val total = kb["MemTotal"] ?: return null
        val avail = kb["MemAvailable"] ?: return null
        return ProcMeminfo(total * 1024, avail * 1024, (kb["SwapTotal"] ?: 0L) * 1024, (kb["SwapFree"] ?: 0L) * 1024)
    }

    /** How serious a trim level is: 0 none, 1 moderate, 2 real shortage. */
    internal fun rank(level: Int): Int = when {
        level == TRIM_RUNNING_MODERATE -> 1
        level >= TRIM_RUNNING_LOW && level != TRIM_UI_HIDDEN -> 2
        else -> 0
    }
}

/**
 * The last memory trim signal Android sent, kept for [holdMs] (a scan that paused for it looks again after that). A
 * milder signal does not hide a worse one still on record.
 */
class TrimTracker(private val holdMs: Long = 60_000) {
    private var level = 0
    private var at = Long.MIN_VALUE

    @Synchronized
    fun onTrim(level: Int, nowMs: Long) {
        val current = level(nowMs)
        if (current == 0 || MemoryPolicy.rank(level) >= MemoryPolicy.rank(current)) {
            this.level = level
            at = nowMs
        }
    }

    @Synchronized
    fun level(nowMs: Long): Int = if (level != 0 && nowMs - at <= holdMs) level else 0
}
