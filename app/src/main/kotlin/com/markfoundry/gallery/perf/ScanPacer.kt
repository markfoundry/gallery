package com.markfoundry.gallery.perf

/**
 * What a scan calls between two units of work (a photo): [between] sleeps as the budget says and says whether to go on.
 * [NONE] never waits (tests, and any scan that is not paced).
 */
interface Pacing {
    /**
     * Blocks for a duty-cycle sleep (or, for a scan that waits in the process, a pause until the phone recovers), then
     * returns true; false means stop the pass: it was asked to stop, or (see [deferredFor]) the phone said pause.
     * [whenPaused] is told the [Reason] and how long the pause has lasted at the start of every waiting round, so the scan
     * can let go of its sessions. It is never called for an automatic pass, which does not wait.
     *
     * Never call it on the main thread: it sleeps.
     */
    fun between(whenPaused: (Reason, Long) -> Unit = { _, _ -> }): Boolean

    /**
     * Why the last [between] said stop when it was not asked to: the phone said pause and this is an unattended (automatic)
     * pass, which saves its checkpoint and ends at once instead of sleeping inside a running WorkManager job (a sleeping job
     * keeps the process "running", so Android would kill the user's cached apps before it, and holds a wake lock). The
     * worker then asks to be run again later. Null when the stop was a request, or after a [between] that returned true.
     */
    val deferredFor: Reason? get() = null

    /** Milliseconds this pass has spent paused in the process (zero for an automatic pass), so a rate can leave them out. */
    val pausedMs: Long get() = 0L

    /**
     * Ask before the pass opens anything (a 100 MB model, the library): false when it would only be paused at its first
     * photo, so an unattended pass that is to be deferred ([deferredFor] is set) costs nothing. A pass someone is waiting
     * for always starts: it waits in the process.
     */
    fun mayStart(): Boolean = true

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
 * - While the budget says pause, an unattended (automatic) pass stops at once with [deferredFor] set: its worker returns
 *   and is run again later, so nothing sleeps inside a running job. A pass the user started or opened waits in the
 *   process in rounds, 5 s, then 10, 20, up to 60 ([Backoff]), looking at the phone after each, and the time spent paused
 *   is never counted as work.
 * - Every wait is cut into pieces ([SLICE_MS], and [PAUSED_SLICE_MS] while paused) that look at [shouldStop], so a stopped
 *   scan never lingers.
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
    private var deferred: Reason? = null
    private var pausedTotal = 0L

    override val deferredFor: Reason? get() = deferred
    override val pausedMs: Long get() = pausedTotal

    /** Starts the clock for the first unit. */
    fun begin() {
        markWall = now()
        markCpu = cpuMs()
    }

    override fun mayStart(): Boolean {
        deferred = null
        if (shouldStop()) return false
        val decision = ScanBudget.decide(state(), job)
        if (decision.verdict != Verdict.PAUSE || !job.unattended) return true
        val reason = decision.reason ?: Reason.THERMAL
        deferred = reason
        report(ScanCondition.Paused(reason), backoff.peek())
        return false
    }

    override fun between(whenPaused: (Reason, Long) -> Unit): Boolean {
        deferred = null
        val workWall = now() - markWall
        val workCpu = cpuMs() - markCpu
        if (shouldStop()) return false
        var decision = ScanBudget.decide(state(), job)
        var pausedHere = 0L
        while (decision.verdict == Verdict.PAUSE) {
            val reason = decision.reason ?: Reason.THERMAL
            if (job.unattended) {
                // The checkpoint is the scan's own business (it saves on every stop); here only the line and the state file.
                deferred = reason
                report(ScanCondition.Paused(reason), backoff.peek())
                return false
            }
            whenPaused(reason, pausedHere)
            val round = backoff.next()
            report(ScanCondition.Paused(reason), round)
            val before = now()
            val ok = wait(round, PAUSED_SLICE_MS)
            val spent = now() - before
            pausedHere += spent
            pausedTotal += spent
            if (!ok) return false
            decision = ScanBudget.decide(state(), job)
        }
        backoff.reset()
        report(ScanCondition.of(decision), 0L)
        if (!wait(duty.sleepAfter(workCpu, workWall, decision.cores), SLICE_MS)) return false
        markWall = now()
        markCpu = cpuMs()
        return true
    }

    /** Sleeps [ms] in slices of at most [sliceMs]; false when a stop was asked for meanwhile. */
    private fun wait(ms: Long, sliceMs: Long): Boolean {
        var left = ms
        while (left > 0) {
            if (shouldStop()) return false
            val slice = minOf(left, sliceMs)
            sleep(slice)
            left -= slice
        }
        return !shouldStop()
    }

    companion object {
        /** Longest single sleep between photos, so a stop request is noticed within this many milliseconds. */
        const val SLICE_MS = 100L

        /** Longest single sleep while paused: nobody is waiting on the answer, so wake once a second, not ten times. */
        const val PAUSED_SLICE_MS = 1_000L
    }
}

/**
 * A [Pacing] that runs [guard] before it waits (or before it decides to start) and otherwise is [inner]. Written out member by
 * member, not with `by inner`: Kotlin's class delegation does not forward interface members that have a default body
 * (`deferredFor`, `pausedMs`, `mayStart`), and a decorator that silently answered "not deferred" made the first release build
 * wipe the paused status line it had just reported.
 */
class GuardedPacing(private val inner: Pacing, private val guard: () -> Unit) : Pacing {
    override fun between(whenPaused: (Reason, Long) -> Unit): Boolean {
        guard()
        return inner.between(whenPaused)
    }

    override fun mayStart(): Boolean = inner.mayStart()
    override val deferredFor: Reason? get() = inner.deferredFor
    override val pausedMs: Long get() = inner.pausedMs
}
