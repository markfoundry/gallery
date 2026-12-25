package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.MediaItem

/**
 * The steps between the file check, the estimate and a run that need no Android, so the JVM tests reach them
 * (EstimateFlowTest): which photos are sampled, which estimate belongs to which file check, and whether a run may start.
 */
internal object EstimateFlow {
    /**
     * The photos the estimate samples: those that need no choice of the user's beyond portraits and odd sizes, so the
     * picks do not move when the options do and the samples are photos a default run converts. Only a library with no
     * such photo at all is sampled from the rest.
     */
    fun samplePool(candidates: List<Candidate>): List<Candidate> =
        candidates.filter { !it.ultraHdr && !it.extraImages }.ifEmpty { candidates }

    /** An estimate belongs to one run of the file check ([ConvertEngine.Scan.generation]) and one preset. */
    fun estimateKey(scanGeneration: Long, preset: QualityPreset): Long = scanGeneration * 31 + preset.ordinal

    /**
     * [s] with [estimate] stored, if it was made for the file check [s] holds now. A file check that ran again meanwhile
     * (even one with the same fingerprint, which a forced check gives) has its own generation: the old answer is dropped.
     */
    fun accept(s: ConvertEngine.State, generation: Long, estimate: ConvertEngine.Estimate): ConvertEngine.State =
        if (s.scan?.generation == generation) s.copy(estimates = s.estimates + (estimate.preset to estimate)) else s

    sealed interface Start {
        /** The photos (of one snapshot of the state) and the quality of the estimate the run is offered at. */
        class Go(val items: List<MediaItem>, val quality: Int) : Start

        data class Refused(val why: String) : Start
    }

    const val WHY_NO_ESTIMATE = "The check of your photos changed while you were looking. Wait for the line under the title to settle, then try again."
    const val WHY_GATE_CLOSED = "Convert is off for this quality: see the line under the title."
    const val WHY_NOTHING = "No photo is left to convert with these choices."
    const val WHY_BUSY = "A conversion is already running or has JPGs waiting for Trash. Finish it first."

    /** One decision from one snapshot [s]: the estimate, the file check and the choices that are read together. */
    fun start(s: ConvertEngine.State, options: RunOptions): Start {
        val scan = s.scan ?: return Start.Refused(WHY_NO_ESTIMATE)
        val estimate = s.estimates[options.preset] ?: return Start.Refused(WHY_NO_ESTIMATE)
        if (!estimate.decision.canRun) return Start.Refused(WHY_GATE_CLOSED)
        if (s.running || s.run?.let { !it.ended || it.waitingForTrash().isNotEmpty() } == true) return Start.Refused(WHY_BUSY)
        val eligible = ConvertPlan.eligible(scan.candidates, scan.skipped, scan.nowMs, options.allow, options.onlyOlderThanWeek)
        if (eligible.items.isEmpty()) return Start.Refused(WHY_NOTHING)
        return Start.Go(eligible.items, estimate.quality)
    }
}
