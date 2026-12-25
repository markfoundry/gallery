package com.markfoundry.gallery.convert

import com.markfoundry.gallery.domain.CleanupFormat
import java.util.Locale
import kotlin.math.roundToInt

/** The line under the title and whether Convert is on: when it is off, the line says why. */
data class GateLine(val line: String, val canConvert: Boolean)

/** One row of the screen's "Details": a headline and the lines under it. */
data class DetailRow(val headline: String, val lines: List<String>)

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

    const val PORTRAITS_WARNING = "Their HEIC can't keep the data Samsung Gallery uses to change the background blur"
    const val ODD_SIZE_NOTE = "Photos with an odd size lose one pixel row or column"
    const val ULTRA_HDR_WARNING = "They look like normal photos; the extra highlight brightness on HDR screens is lost"
    const val EXTRA_IMAGES_WARNING = "The extra picture (a depth map or a second shot) is dropped"

    /** An option's helper line: how many photos it concerns, then what is lost. */
    fun choiceText(count: Int, note: String, locale: Locale = Locale.getDefault()): String = "${CleanupFormat.count(count, "photo", "photos", locale)}. $note"

    /** What the confirm dialog says is lost: only the choices that are on and have photos, then the one thing about HEIC itself. */
    fun caveats(allow: Allow, counts: ConvertPlan.ChoiceCounts): List<String> = buildList {
        if (allow.portraits && counts.portraits > 0) add("Portraits lose the data Samsung Gallery uses to change their blur.")
        if (allow.ultraHdr && counts.ultraHdr > 0) add("Ultra HDR photos lose their extra highlight brightness on HDR screens.")
        if (allow.extraImages && counts.extraImages > 0) add("Photos with extra images inside lose those pictures.")
        if (allow.trimOdd && counts.oddSizes > 0) add("Photos with an odd size lose one pixel row or column.")
        add("Some apps and websites can't open HEIC.")
    }

    private fun photos(n: Int, locale: Locale) = CleanupFormat.count(n, "sample photo", "sample photos", locale)

    /**
     * The estimate's answer in plain words, with the measured numbers (HEIC-CONVERT.md, "Why the button is off"): what
     * share of the samples made a good HEIC and so what to expect, or why this phone's encoder cannot do it.
     */
    fun gate(d: Decision, eligibleBytes: Long, locale: Locale = Locale.getDefault()): String = when (d.verdict) {
        GateVerdict.CAN_RUN -> {
            val saving = "about ${CleanupFormat.size(d.savingFor(eligibleBytes), locale)} smaller (estimate), once the JPGs leave Trash"
            if (d.passed == d.samples) {
                "${if (d.samples == 1) "The sample photo" else "All ${d.samples} sample photos"} made a good HEIC: nearly all photos are expected to convert, $saving"
            } else {
                val (a, b) = d.expectedShare()
                "${d.passed} of ${d.samples} sample photos made a good HEIC: about $a of $b photos are expected to convert, $saving"
            }
        }
        GateVerdict.NOT_SMALLER -> {
            val pct = ((d.ratioAtFloor ?: 1.0) * 100).roundToInt()
            "At the quality that looks the same (${d.quality}), this phone's HEIC is $pct% of the JPG's size on average, measured on ${photos(d.reached, locale)}. " +
                "Converting would save almost nothing, so your JPGs stay as they are."
        }
        GateVerdict.TOO_FEW_GOOD -> {
            val tried = "tried up to quality ${d.rounds.last().quality}"
            if (d.samples == 1) {
                "The sample photo did not make a HEIC that looks the same as its JPG ($tried), so your JPGs stay as they are."
            } else if (d.reached == 0) {
                "None of the ${d.samples} sample photos made a HEIC that looks the same as its JPG ($tried), so your JPGs stay as they are."
            } else {
                "Only ${d.reached} of ${d.samples} sample photos made a HEIC that looks the same as its JPG ($tried), so your JPGs stay as they are."
            }
        }
        GateVerdict.NO_HEIC -> noHeic(d, locale)
        GateVerdict.NO_SAMPLES -> "No photo could be tried as a sample, so your JPGs stay as they are."
    }

    private val encoderReasons = setOf(SkipReason.FAILED_CHECK, SkipReason.NOT_SAVED)

    /** No sample made a HEIC: the encoder's fault only when that is what stopped them; else the reason the photos could not be tried. */
    private fun noHeic(d: Decision, locale: Locale): String {
        val which = if (d.samples == 1) "the sample photo" else "the ${d.samples} sample photos"
        val reasons = d.stayReasons
        if (reasons.isEmpty() || reasons.keys.any { it in encoderReasons }) return "This phone's encoder made no HEIC from $which, so your JPGs stay as they are."
        return "$which could not be tried (${reasons(reasons, locale)}), so your JPGs stay as they are.".replaceFirstChar { it.uppercase() }
    }

    /**
     * The line under the title and whether Convert is on. Every way Convert can be off has its own words: nothing left
     * under the choices made, still working it out, the gate said no, or the phone has too little room for the HEICs
     * while the JPGs wait in Trash.
     * [freeBytes] below 0 is unknown and blocks nothing. [likeSampleBytes] is the part of [eligibleBytes] in photos as big
     * as the samples: the saving is claimed for those only. [failed]: the estimate could not be made (a retry is offered).
     */
    fun gateLine(
        d: Decision?,
        estimating: Boolean,
        eligibleCount: Int,
        eligibleBytes: Long,
        freeBytes: Long,
        locale: Locale = Locale.getDefault(),
        likeSampleBytes: Long = eligibleBytes,
        failed: Boolean = false,
    ): GateLine = when {
        eligibleCount == 0 -> GateLine("No photo can be converted with the choices below. Turn one on to include more.", false)
        failed && !estimating && d == null -> GateLine("The saving could not be worked out: a photo could not be read or the encoder stopped. Try again.", false)
        estimating || d == null -> GateLine("Working out the saving on a few photos. Convert turns on when that is done.", false)
        !d.canRun -> GateLine(gate(d, likeSampleBytes, locale), false)
        freeBytes in 0 until d.neededFor(eligibleBytes) -> GateLine(
            "Not enough free space: a run needs about ${CleanupFormat.size(d.neededFor(eligibleBytes), locale)} free while the JPGs wait in Trash, " +
                "and this phone has ${CleanupFormat.size(freeBytes, locale)}.",
            false,
        )
        else -> GateLine(gate(d, likeSampleBytes, locale), true)
    }

    /** High fails the gate and Smaller would pass: say so and offer it (never switched silently). */
    fun offersSmaller(current: Decision?, smaller: Decision?): Boolean =
        current != null && smaller != null && current.preset == QualityPreset.HIGH && smaller.preset == QualityPreset.SMALLER && !current.canRun && smaller.canRun

    fun smallerOffer(smaller: Decision, eligibleBytes: Long, locale: Locale = Locale.getDefault()): String =
        "Smaller would work: ${smaller.passed} of ${smaller.samples} sample photos made a good HEIC at that setting, " +
            "about ${CleanupFormat.size(smaller.savingFor(eligibleBytes), locale)} smaller (estimate)."

    /**
     * "2,683 will be tried, about 1,800 expected to convert; 2,417 stay JPG": under the Convert button. Every photo is
     * checked again when its turn comes and stays a JPG when its HEIC is not good enough, so only the estimate's share
     * ([expected], when it is known) is claimed.
     */
    fun willConvert(tried: Int, stay: Int, expected: Int? = null, locale: Locale = Locale.getDefault()): String {
        val head = "${CleanupFormat.count(tried, locale)} will be tried"
        val share = when {
            expected == null -> ""
            expected >= tried -> ", nearly all expected to convert"
            else -> ", about ${CleanupFormat.count(expected, locale)} expected to convert"
        }
        return "$head$share; ${CleanupFormat.count(stay, locale)} ${if (stay == 1) "stays" else "stay"} JPG"
    }

    /**
     * The heading of the reasons: the number of different photos that stay. When the reasons' counts add up to more
     * ([reasonTotal] above [stay]) it says why, so nobody adds them up.
     */
    fun staying(stay: Int, reasonTotal: Int, locale: Locale = Locale.getDefault()): String {
        val head = if (stay == 1) "1 photo stays as JPG" else "${CleanupFormat.count(stay, locale)} photos stay as JPG"
        return if (reasonTotal > stay) "$head. A photo can have more than one reason, so the counts below can add up to more." else head
    }

    /** The sample table behind the decision: each sample at every quality tried, so the numbers show why. */
    fun details(d: Decision, locale: Locale = Locale.getDefault()): List<DetailRow> {
        val chosen = d.chosen ?: return listOf(DetailRow("No sample photo was tried", emptyList()))
        val floor = String.format(locale, "%.2f", d.preset.floor)
        val head = DetailRow(
            if (d.canRun) "Quality ${d.quality} chosen: ${d.passed} of ${d.samples} samples pass" else "Best was quality ${d.quality}: ${d.passed} of ${d.samples} samples pass (${minOf(SpaceEstimate.MIN_PASSED, d.samples)} needed)",
            listOf(
                "Tried ${d.rounds.joinToString(", ") { it.quality.toString() }}.",
                "A sample passes when its HEIC looks the same (SSIM at least $floor) and is at least 10% smaller than its JPG.",
            ),
        )
        val rows = chosen.results.indices.map { i ->
            val final = chosen.results[i]
            val label = final.label.takeIf { it.isNotEmpty() }?.let { ", $it" }.orEmpty()
            val verdict = if (final.passed(d.preset)) "passes" else "stays JPG"
            DetailRow(
                "Sample ${i + 1}, ${CleanupFormat.size(final.jpgBytes, locale)}$label: $verdict",
                d.rounds.map { round -> attempt(round.quality, round.results[i], d.preset, floor, locale) },
            )
        }
        return listOf(head) + rows
    }

    private fun attempt(quality: Int, s: SampleResult, preset: QualityPreset, floor: String, locale: Locale): String {
        if (!s.madeHeic) return "q$quality: no HEIC"
        val pct = (s.heicBytes!! * 100.0 / s.jpgBytes.coerceAtLeast(1)).roundToInt()
        val status = when {
            s.passed(preset) -> "pass"
            !s.reachedFloor(preset) -> "looks different (needs $floor)"
            else -> "not 10% smaller"
        }
        return "q$quality: SSIM ${String.format(locale, "%.3f", s.ssim)}, ${CleanupFormat.size(s.heicBytes, locale)} ($pct% of the JPG), $status"
    }

    /** Kept JPGs of [run]: those skipped by a rule, by reason, and how many failed when tried. */
    fun keptCounts(run: RunState): Pair<Map<SkipReason, Int>, Int> {
        val kept = run.kept().mapNotNull { it.reason }
        val (failed, skipped) = kept.partition { it.failure }
        return skipped.groupingBy { it }.eachCount() to failed.size
    }

    /** A run stopped because the tags could not take the photos' data over (the tags file cannot be read, or something it holds is not on disk). */
    const val NOT_READY = "Stopped: your tags could not be read or saved, so nothing more was converted. Open Tags and choose Try again, then come back to Cleanup."

    /** Undo all stopped because a store could not give the photos back: nothing was deleted, and asking again is safe. */
    fun undoBlocked(stores: List<String>): String =
        if ("tags" in stores) {
            "Undo all stopped: your tags could not be put back on the JPGs, so nothing was deleted. Open Tags and choose Try again, then Undo all again."
        } else {
            "Undo all stopped: ${stores.joinToString(", ")} could not be put back on the JPGs, so nothing was deleted. Try Undo all again."
        }

    /** The notification at the end of a run, or null when there is nothing to say (paused, nothing run). */
    fun ended(end: ConvertRun.End, run: RunState?, locale: Locale = Locale.getDefault()): String? {
        if (run == null) return null
        return when (end) {
            ConvertRun.End.NO_SPACE -> "Stopped: this phone is nearly full. Free some space, then resume in Cleanup."
            ConvertRun.End.NOT_READY -> NOT_READY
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

