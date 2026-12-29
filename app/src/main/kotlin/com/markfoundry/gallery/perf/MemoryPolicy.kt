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
 * killing other apps with 1.7 GB "available" and swap 93% full: available memory alone does not say it, so swap counts
 * too, but only together with the available memory (a Samsung lives at 90% swap all day).
 *
 * Trim signals: Android 14 and later send only [TRIM_UI_HIDDEN] and [TRIM_BACKGROUND], which say what the user did, not
 * what memory is. They are lifecycle signals ([isLifecycleTrim]): the app lets go of caches, and the pressure comes from
 * what `ActivityManager.getMemoryInfo` and `/proc/meminfo` say. The RUNNING_* levels older Android still sends count as
 * pressure when they come.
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
    private const val SWAP_FULL = 0.90
    private const val SWAP_MIN_BYTES = 512L * 1024 * 1024

    /** The line below which Android starts killing: twice its own low-memory threshold, or a tenth of the RAM. */
    fun criticalLine(sample: MemorySample): Long = maxOf(sample.thresholdBytes * 2, (sample.totalBytes * CRITICAL_RAM_SHARE).toLong())

    /**
     * The numbers a memory pause was decided on, for the log: what is available, Android's own low-memory threshold, the line the policy
     * measures against ([criticalLine]), swap in use as a percentage, the system's flag, and the last trim level Android sent (0 for none): a pause
     * can come from a trim alone, with every number above healthy. Counts only.
     */
    fun describe(sample: MemorySample, trimLevel: Int = 0): String =
        "availMb=${mb(sample.availBytes)} thresholdMb=${mb(sample.thresholdBytes)} lineMb=${mb(criticalLine(sample))} " +
            "swapUsedPct=${(swapUsed(sample) * 100).toInt()} systemLow=${if (sample.lowMemory) "yes" else "no"} trimLevel=$trimLevel"

    private fun mb(bytes: Long): Long = bytes / (1024 * 1024)

    /** Share of swap in use (0 to 1), or 0 for a swap too small to mean anything. */
    fun swapUsed(sample: MemorySample): Double =
        if (sample.swapTotalBytes >= SWAP_MIN_BYTES) 1.0 - sample.swapFreeBytes.toDouble() / sample.swapTotalBytes else 0.0

    /** The line [MemoryJudge] measures recovery against: twice as high while swap is nearly full. */
    internal fun effectiveLine(sample: MemorySample): Long = criticalLine(sample) * (if (swapUsed(sample) > SWAP_FULL) 2 else 1)

    /**
     * CRITICAL: the system's own low-memory flag, less than the critical line available, swap over 90% with less than
     * twice the line, or a RUNNING_LOW or worse trim. ELEVATED: less than twice the line, swap over 85% with less than
     * three times the line, or RUNNING_MODERATE. Swap alone never changes anything. Use [MemoryJudge] for the version
     * with hysteresis.
     */
    fun pressure(sample: MemorySample, trimLevel: Int = 0): MemoryPressure {
        val line = criticalLine(sample)
        val swap = swapUsed(sample)
        val trim = rank(trimLevel)
        return when {
            sample.lowMemory || sample.availBytes < line || (swap > SWAP_FULL && sample.availBytes < line * 2) || trim >= 2 -> MemoryPressure.CRITICAL
            sample.availBytes < line * 2 || (swap > SWAP_SQUEEZED && sample.availBytes < line * 3) || trim == 1 -> MemoryPressure.ELEVATED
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

    /** How serious a trim level is as pressure: 0 none (including every lifecycle level), 1 moderate, 2 real shortage. */
    internal fun rank(level: Int): Int = when (level) {
        TRIM_RUNNING_MODERATE -> 1
        TRIM_RUNNING_LOW, TRIM_RUNNING_CRITICAL -> 2
        else -> 0
    }

    /** UI hidden, background, moderate and complete: the app left the screen or sits in the cached list. Release caches. */
    fun isLifecycleTrim(level: Int): Boolean = level >= TRIM_UI_HIDDEN
}

/**
 * [MemoryPolicy.pressure] with hysteresis, so a phone hovering at the critical line does not flip a scan between paused
 * and running (each flip closes and reopens a 100 MB model). Once CRITICAL it stays so until the available memory has
 * been at least 1.5 times the line for two samples in a row and the system's flag is off. Thread-safe.
 */
class MemoryJudge {
    private var latched = false
    private var good = 0

    @Synchronized
    fun judge(sample: MemorySample, trimLevel: Int = 0): MemoryPressure {
        val raw = MemoryPolicy.pressure(sample, trimLevel)
        if (raw == MemoryPressure.CRITICAL) {
            latched = true
            good = 0
            return raw
        }
        if (!latched) return raw
        val clear = sample.availBytes >= MemoryPolicy.effectiveLine(sample) * 3 / 2
        good = if (clear) good + 1 else 0
        if (good < RECOVERY_SAMPLES) return MemoryPressure.CRITICAL
        latched = false
        good = 0
        return raw
    }

    private companion object {
        const val RECOVERY_SAMPLES = 2
    }
}

/**
 * The last memory-pressure trim signal Android sent (RUNNING_MODERATE, LOW or CRITICAL: older Android only), kept for
 * [holdMs] (a scan that paused for it looks again after that). A milder signal does not hide a worse one still on
 * record, and lifecycle levels are not recorded at all. [reset] forgets it when the user comes back to the app.
 */
class TrimTracker(private val holdMs: Long = 60_000) {
    private var level = 0
    private var at = Long.MIN_VALUE

    @Synchronized
    fun reset() {
        level = 0
    }

    @Synchronized
    fun onTrim(level: Int, nowMs: Long) {
        if (MemoryPolicy.rank(level) == 0) return
        val current = level(nowMs)
        if (current == 0 || MemoryPolicy.rank(level) >= MemoryPolicy.rank(current)) {
            this.level = level
            at = nowMs
        }
    }

    @Synchronized
    fun level(nowMs: Long): Int = if (level != 0 && nowMs - at <= holdMs) level else 0
}
