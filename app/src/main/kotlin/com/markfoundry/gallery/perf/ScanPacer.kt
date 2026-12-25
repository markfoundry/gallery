package com.markfoundry.gallery.perf

/**
 * What a scan calls between two units of work (a photo): [between] sleeps as the budget says and says whether to go on.
 * [NONE] never waits (tests, and any scan that is not paced).
 */
interface Pacing {
    /**
     * Blocks as long as the phone says (a duty-cycle sleep, or a pause until it recovers), then returns true; false
     * means stop the pass (it was asked to stop). [whenPaused] is told the [Reason] and how long the pause has lasted
     * at the start of every waiting round, so the scan can let go of its sessions.
     */
    fun between(whenPaused: (Reason, Long) -> Unit = { _, _ -> }): Boolean

    companion object {
        val NONE: Pacing = object : Pacing {
            override fun between(whenPaused: (Reason, Long) -> Unit): Boolean = true
        }
    }
}

/**
 * Thrown by a scan loop that cannot return a value when [Pacing.between] says stop because a higher-priority scan took
 * the gate (never for a user cancel, which is the usual cancellation). Whatever was done is already saved.
 */
class ScanYielded : RuntimeException("The scan made way for another")

/**
 * The [Pacing] of one scan. Blocking by design: a scan runs on its own background thread and a sleep there costs
 * nothing. Time, CPU, sleeping and the phone's state come in as functions, so every rule runs on the JVM with a fake
 * clock. Call [begin] when the first unit starts, then [between] after each unit.
 *
 * - After a unit it sleeps [DutyCycle]'s share, so the scan averages the budget's cores ([ScanBudget.decide]).
 * - While the budget says pause it waits in rounds, 5 s, then 10, 20, up to 60 ([Backoff]), looking at the phone after
 *   each; time spent paused is never counted as work.
 * - Every wait is cut into [SLICE_MS] pieces that look at [shouldStop], so a stopped scan never lingers.
 */
class ScanPacer(
    private val job: ScanJob,
    private val state: () -> DeviceState,
    private val now: () -> Long,
    private val cpuMs: () -> Long,
    private val sleep: (Long) -> Unit,
    private val shouldStop: () -> Boolean = { false },
    /** The scan's condition for the status line, and the next backoff step (0 once running). */
    private val report: (ScanCondition, Long) -> Unit = { _, _ -> },
    private val backoff: Backoff = Backoff(),
    private val duty: DutyCycle = DutyCycle(),
) : Pacing {
    private var markWall = 0L
    private var markCpu = 0L

    /** Starts the clock for the first unit. */
    fun begin() {
        markWall = now()
        markCpu = cpuMs()
    }

    override fun between(whenPaused: (Reason, Long) -> Unit): Boolean {
        val workWall = now() - markWall
        val workCpu = cpuMs() - markCpu
        if (shouldStop()) return false
        var decision = ScanBudget.decide(state(), job)
        var pausedMs = 0L
        while (decision.verdict == Verdict.PAUSE) {
            val reason = decision.reason ?: Reason.THERMAL
            whenPaused(reason, pausedMs)
            val round = backoff.next()
            report(ScanCondition.Paused(reason), round)
            if (!wait(round)) return false
            pausedMs += round
            decision = ScanBudget.decide(state(), job)
        }
        backoff.reset()
        report(ScanCondition.of(decision), 0L)
        if (!wait(duty.sleepAfter(workCpu, workWall, decision.cores))) return false
        markWall = now()
        markCpu = cpuMs()
        return true
    }

    /** Sleeps [ms] in slices; false when a stop was asked for meanwhile. */
    private fun wait(ms: Long): Boolean {
        var left = ms
        while (left > 0) {
            if (shouldStop()) return false
            val slice = minOf(left, SLICE_MS)
            sleep(slice)
            left -= slice
        }
        return !shouldStop()
    }

    companion object {
        /** Longest single sleep, so a stop request is noticed within this many milliseconds. */
        const val SLICE_MS = 100L
    }
}
