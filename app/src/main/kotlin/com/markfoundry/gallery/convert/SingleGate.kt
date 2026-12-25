package com.markfoundry.gallery.convert

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one lock of heavy conversion work in the process: a single-photo (or selection) run, its estimate and its Undo
 * on one side, the bulk tool's estimate, run and Undo all on the other. The owner's phone is short on memory and
 * processor (a 12 MP frame is about 85 MB), and two encoders at once would cost both, or convert the same JPG twice.
 * Whoever holds it is known ([heldBy]), so the side that is refused can say who is working. The bulk tool's own jobs
 * may overlap each other (they always could); what they never do is overlap a single-photo run.
 */
class RunGate {
    enum class Who { SINGLE, BULK }

    enum class Entry(val text: String?) {
        ENTERED(null),
        BULK_RUNNING("A bulk conversion is running."),
        ALREADY_RUNNING("Another conversion is running."),
    }

    private var holder: Who? = null
    private var holds = 0
    private val _flow = MutableStateFlow<Who?>(null)

    val heldBy: Who? @Synchronized get() = holder
    val busy: Boolean get() = heldBy != null

    /** Who holds the gate, for a screen that shows it. */
    val flow: StateFlow<Who?> get() = _flow

    /**
     * Takes the gate for [who] unless the other side holds it. A refused try holds nothing and says who does. The bulk tool's
     * own jobs (its estimate, its run, its Undo all) share it among themselves as they always did; one single-photo run at a time.
     */
    @Synchronized
    fun tryEnter(who: Who): Entry {
        val now = holder
        if (now == null || (now == Who.BULK && who == Who.BULK)) {
            holder = who
            holds++
            _flow.value = who
            return Entry.ENTERED
        }
        return if (now == Who.BULK) Entry.BULK_RUNNING else Entry.ALREADY_RUNNING
    }

    /** Lets go of one hold of [who]; only a holder can, so a side that never entered cannot free the other's. */
    @Synchronized
    fun leave(who: Who) {
        if (holder != who || holds == 0) return
        holds--
        if (holds == 0) {
            holder = null
            _flow.value = null
        }
    }

    /** Waits (blocking, on a worker thread) until [who] has the gate; false when [shouldStop] says to give up first. */
    fun enterBlocking(who: Who, shouldStop: () -> Boolean = { false }, pauseMs: Long = POLL_MS, pause: (Long) -> Unit = Thread::sleep): Boolean {
        while (true) {
            if (tryEnter(who) == Entry.ENTERED) return true
            if (shouldStop()) return false
            pause(pauseMs)
        }
    }

    /** Waits (suspending) until [who] has the gate, at most [maxWaitMs]; false when it never got it. */
    suspend fun enter(who: Who, maxWaitMs: Long = Long.MAX_VALUE, pauseMs: Long = POLL_MS): Boolean {
        var waited = 0L
        while (true) {
            if (tryEnter(who) == Entry.ENTERED) return true
            if (waited >= maxWaitMs) return false
            delay(pauseMs)
            waited += pauseMs
        }
    }

    /**
     * For an estimate: takes the gate for [who], waiting at most [maxWaitMs] while the holder is [who]'s own side (an estimate of an
     * older setting still ending, which cannot be stopped in the middle of an encode), and refusing at once when the other side holds
     * it. The answer is [Entry.ENTERED], or the refusal.
     */
    suspend fun enterUnlessOtherSide(who: Who, maxWaitMs: Long, pauseMs: Long = SHORT_POLL_MS): Entry {
        var waited = 0L
        while (true) {
            val entry = tryEnter(who)
            if (entry == Entry.ENTERED) return entry
            if (heldBy != who || waited >= maxWaitMs) return entry
            delay(pauseMs)
            waited += pauseMs
        }
    }

    companion object {
        const val POLL_MS = 500L
        const val SHORT_POLL_MS = 100L
    }
}

/** The process-wide gate. */
object SingleGate {
    val gate = RunGate()
}
