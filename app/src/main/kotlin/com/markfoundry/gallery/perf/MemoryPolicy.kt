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
 * Which kind of work a reading is judged for. [SCAN]: a model in memory (Smart search, People, Live Text, Cleanup): swap counts, together with
 * the available memory. [LIGHT]: work that holds a few megabytes (the cloud backup's uploads, about 10 MiB each): a phone that lives at 90% swap
 * (RAM Plus on a Samsung) is not short of memory for it, so swap never stops it; it only takes fewer uploads at once ([MemoryPolicy.swapSqueezed]).
 * Only the system's own signals stop light work: its flag, less than the critical line available, a RUNNING_LOW or worse trim.
 */
enum class MemoryRule { SCAN, LIGHT }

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
    private const val HIDDEN_CACHE_SHARE = 0.25

    /** The line below which Android starts killing: twice its own low-memory threshold, or a tenth of the RAM. */
    fun criticalLine(sample: MemorySample): Long = maxOf(sample.thresholdBytes * 2, (sample.totalBytes * CRITICAL_RAM_SHARE).toLong())

    /**
     * The numbers a memory pause was decided on, for the log: what is available, Android's own low-memory threshold, the line the policy
     * measures against ([criticalLine]), swap in use as a percentage ([swapPercent]), the system's flag, and the last trim level Android sent (0 for none): a pause
     * can come from a trim alone, with every number above healthy. Counts only.
     */
    fun describe(sample: MemorySample, trimLevel: Int = 0): String =
        "availMb=${mb(sample.availBytes)} thresholdMb=${mb(sample.thresholdBytes)} lineMb=${mb(criticalLine(sample))} " +
            "swapUsedPct=${swapPercent(sample)} systemLow=${if (sample.lowMemory) "yes" else "no"} trimLevel=$trimLevel"

    /**
     * Swap in use for the log, to a tenth of a percent and rounded up: the rules ask "over 90%" and "over 85%", and a number cut short said 90 for
     * 90.4 on a line that says the uploads were narrowed for it. Rounded up, what is over a line reads as over it, and what is not does not.
     */
    private fun swapPercent(sample: MemorySample): String {
        if (sample.swapTotalBytes < SWAP_MIN_BYTES) return "0.0"
        val used = (sample.swapTotalBytes - sample.swapFreeBytes).coerceIn(0, sample.swapTotalBytes)
        val tenths = (used / 1024 * 1000 + sample.swapTotalBytes / 1024 - 1) / (sample.swapTotalBytes / 1024)
        return "${tenths / 10}.${tenths % 10}"
    }

    /** What a log line says in place of the numbers when the last read of the memory failed: the last good sample is older than the line. */
    const val UNREADABLE = "memory=unreadable"

    /** The numbers for a log line: [describe] of the last sample, [UNREADABLE] when the last read failed, null before any reading. */
    fun describeLast(sample: MemorySample?, trimLevel: Int, readFailed: Boolean): String? = when {
        readFailed -> UNREADABLE
        sample == null -> null
        else -> describe(sample, trimLevel)
    }

    private fun mb(bytes: Long): Long = bytes / (1024 * 1024)

    /** Share of swap in use (0 to 1), or 0 for a swap too small to mean anything. */
    fun swapUsed(sample: MemorySample): Double =
        if (sample.swapTotalBytes >= SWAP_MIN_BYTES) 1.0 - sample.swapFreeBytes.toDouble() / sample.swapTotalBytes else 0.0

    /** The line [MemoryJudge] measures recovery against: for a [MemoryRule.SCAN] twice as high while swap is nearly full, for [MemoryRule.LIGHT] never. */
    internal fun effectiveLine(sample: MemorySample, rule: MemoryRule = MemoryRule.SCAN): Long =
        criticalLine(sample) * (if (rule == MemoryRule.SCAN && swapUsed(sample) > SWAP_FULL) 2 else 1)

    /**
     * Swap is full (over 90%) with less than twice the critical line available: the band in which swap pauses a [MemoryRule.SCAN]. Light work goes
     * on, with fewer uploads at once, while it lasts. The scan rule's wider band (over 85%, under three lines) narrowed uploads too until the S24
     * spent about 80% of an evening's run at one upload with nothing short: 1.35 MB/s against 2.0 to 2.2 for two or three.
     */
    fun swapSqueezed(sample: MemorySample): Boolean = swapUsed(sample) > SWAP_FULL && sample.availBytes < criticalLine(sample) * 2

    /**
     * CRITICAL: the system's own low-memory flag, less than the critical line available, swap over 90% with less than
     * twice the line, or a RUNNING_LOW or worse trim. ELEVATED: less than twice the line, swap over 85% with less than
     * three times the line, or RUNNING_MODERATE. Swap alone never changes anything. For [MemoryRule.LIGHT] the swap clauses are left out: only
     * the flag, the line and the trim stop it, and less than twice the line (or RUNNING_MODERATE) slows it. Use [MemoryJudge] for the version
     * with hysteresis.
     */
    fun pressure(sample: MemorySample, trimLevel: Int = 0, rule: MemoryRule = MemoryRule.SCAN): MemoryPressure {
        val line = criticalLine(sample)
        val swap = if (rule == MemoryRule.SCAN) swapUsed(sample) else 0.0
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

    /**
     * How much of their full size the picture caches (thumbnails, face crops) keep after a trim [level], 0 to 1. The app
     * left the screen ([TRIM_UI_HIDDEN]): a quarter, about the screen it will come back to, so a short trip to another
     * app shows no placeholders on return. In the cached list ([TRIM_BACKGROUND] and beyond), or a real shortage
     * (RUNNING_LOW and worse): nothing. Android 14 and later send only the first two, and a process a job keeps alive
     * never gets the second, so a cache that waits for it stays full for hours.
     */
    fun cacheShare(level: Int): Double = when {
        rank(level) >= 2 || level >= TRIM_BACKGROUND -> 0.0
        level >= TRIM_UI_HIDDEN -> HIDDEN_CACHE_SHARE
        else -> 1.0
    }
}

/**
 * [MemoryPolicy.pressure] with hysteresis, so a phone hovering at the critical line does not flip a scan between paused
 * and running (each flip closes and reopens a 100 MB model). Once CRITICAL it stays so until the available memory has
 * been at least 1.5 times the line for two samples in a row and the system's flag is off. Thread-safe. One judge per [MemoryRule]: each
 * keeps its own latch, so the scanners' doubled recovery line never holds uploads.
 */
class MemoryJudge(private val rule: MemoryRule = MemoryRule.SCAN) {
    private var latched = false
    private var good = 0

    @Synchronized
    fun judge(sample: MemorySample, trimLevel: Int = 0): MemoryPressure {
        val raw = MemoryPolicy.pressure(sample, trimLevel, rule)
        if (raw == MemoryPressure.CRITICAL) {
            latched = true
            good = 0
            return raw
        }
        if (!latched) return raw
        val clear = sample.availBytes >= MemoryPolicy.effectiveLine(sample, rule) * 3 / 2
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

/** One reading judged for both kinds of work: [scan] for the scanners, [light] for uploads, and whether swap alone narrows the uploads ([MemoryPolicy.swapSqueezed]). */
data class MemoryReading(val scan: MemoryPressure, val light: MemoryPressure, val swapSqueezed: Boolean)

/**
 * The two [MemoryJudge]s, one per rule, both fed every sample (a latch that is not fed forgets how the phone was). Thread-safe. What cannot be read
 * never widens the uploads: [swapSqueezed] keeps the last answer while swap is unknown ([judge] with `swapKnown` false: `/proc/meminfo` was unreadable, so
 * the sample's swap of 0 says nothing) and when the whole reading failed ([unreadable]).
 */
class MemoryJudges {
    private val scan = MemoryJudge(MemoryRule.SCAN)
    private val light = MemoryJudge(MemoryRule.LIGHT)
    private var swapSqueezed = false

    @Synchronized
    fun judge(sample: MemorySample, trimLevel: Int = 0, swapKnown: Boolean = true): MemoryReading {
        if (swapKnown) swapSqueezed = MemoryPolicy.swapSqueezed(sample)
        return MemoryReading(scan.judge(sample, trimLevel), light.judge(sample, trimLevel), swapSqueezed)
    }

    /** The reading when memory could not be read at all: nothing is short as far as anyone can tell (as before), and the uploads keep the narrowing they had. */
    @Synchronized
    fun unreadable(): MemoryReading = MemoryReading(MemoryPressure.NONE, MemoryPressure.NONE, swapSqueezed)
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
