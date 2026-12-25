package com.markfoundry.gallery.convert

import com.markfoundry.gallery.domain.CleanupFormat
import java.util.Locale

/** The converter's lines (plan h), in one place so the screen, the notification and TalkBack say the same. */
object ConvertText {
    /** "Converted 120 of 1,508, 310 MB smaller so far". */
    fun progress(done: Int, total: Int, savedBytes: Long, locale: Locale = Locale.getDefault()): String {
        val head = "Converted ${CleanupFormat.count(done, locale)} of ${CleanupFormat.count(total, locale)}"
        return if (savedBytes > 0) "$head, ${CleanupFormat.size(savedBytes, locale)} smaller so far" else head
    }

    /** "14 Motion Photos, 6 Portraits, 2 already small": most first, then by name. */
    fun reasons(counts: Map<SkipReason, Int>, locale: Locale = Locale.getDefault()): String = counts.entries
        .filter { it.value > 0 }
        .sortedWith(compareByDescending<Map.Entry<SkipReason, Int>> { it.value }.thenBy { it.key.many.lowercase(locale) })
        .joinToString(", ") { (reason, n) -> "${CleanupFormat.count(n, locale)} ${if (n == 1) reason.one else reason.many}" }

    /**
     * The done line: "2.4 GB smaller once Trash empties. 1,480 converted, 28 skipped: 14 Motion Photos, ...". The space
     * really comes back only when the JPGs leave Trash (30 days, or emptied by hand), so it says so.
     */
    fun summary(converted: Int, savedBytes: Long, skipped: Map<SkipReason, Int>, failed: Int, locale: Locale = Locale.getDefault()): String {
        if (converted == 0 && skipped.values.sum() == 0 && failed == 0) return "Nothing was converted."
        val parts = StringBuilder()
        if (converted > 0) parts.append("${CleanupFormat.size(savedBytes, locale)} smaller once Trash empties. ")
        parts.append("${CleanupFormat.count(converted, locale)} converted")
        val nSkipped = skipped.values.sum()
        if (nSkipped > 0) parts.append(", ${CleanupFormat.count(nSkipped, locale)} skipped: ${reasons(skipped, locale)}")
        if (failed > 0) parts.append(", ${CleanupFormat.count(failed, locale)} couldn't be converted")
        return parts.append('.').toString()
    }

    /** "About 3.4 GB". */
    fun estimate(bytes: Long, locale: Locale = Locale.getDefault()): String = "About ${CleanupFormat.size(bytes, locale)}"

    /** "1,508 JPGs, 6.6 GB". */
    fun eligible(count: Int, bytes: Long, locale: Locale = Locale.getDefault()): String =
        "${CleanupFormat.count(count, "JPG", "JPGs", locale)}, ${CleanupFormat.size(bytes, locale)}"

    /** Kept JPGs of [run]: those skipped by a rule, by reason, and how many failed when tried. */
    fun keptCounts(run: RunState): Pair<Map<SkipReason, Int>, Int> {
        val kept = run.kept().mapNotNull { it.reason }
        val (failed, skipped) = kept.partition { it.failure }
        return skipped.groupingBy { it }.eachCount() to failed.size
    }

    /** The notification at the end of a run, or null when there is nothing to say (paused, nothing run). */
    fun ended(end: ConvertRun.End, run: RunState?, locale: Locale = Locale.getDefault()): String? {
        if (run == null) return null
        return when (end) {
            ConvertRun.End.NO_SPACE -> "Stopped: this phone is nearly full. Free some space, then resume in Cleanup."
            ConvertRun.End.DONE -> {
                val waiting = run.waitingForTrash().size
                if (waiting > 0) {
                    "${CleanupFormat.count(waiting, "HEIC is", "HEICs are", locale)} ready. Open Cleanup to move their JPGs to Trash."
                } else {
                    val (skipped, failed) = keptCounts(run)
                    summary(run.converted().size, run.savedBytes(), skipped, failed, locale)
                }
            }
            ConvertRun.End.STOPPED, ConvertRun.End.NO_RUN -> null
        }
    }
}

