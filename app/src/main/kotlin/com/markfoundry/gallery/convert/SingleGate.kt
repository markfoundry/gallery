package com.markfoundry.gallery.convert

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * One single-photo (or selection) conversion or compression at a time, and never beside a bulk run: the owner's phone
 * is short on memory and processor, and two encoders at once would cost both. The bulk tool's own lock is private to
 * [ConvertEngine], so this reads its public state ([bulkBusy]); the bulk side needs one line to read [SingleGate.busy]
 * back (see docs/HEIC-CONVERT.md, "One photo").
 */
class RunGate {
    enum class Entry(val text: String?) {
        ENTERED(null),
        BULK_RUNNING("A bulk conversion is running."),
        ALREADY_RUNNING("Another conversion is running."),
    }

    private val held = AtomicBoolean(false)
    private val _busy = MutableStateFlow(false)
    val busy: Boolean get() = held.get()
    val flow: StateFlow<Boolean> get() = _busy

    /** Takes the gate unless a bulk run is on or another run holds it. A refused try holds nothing. */
    fun tryEnter(bulkBusy: Boolean): Entry {
        if (bulkBusy) return Entry.BULK_RUNNING
        if (!held.compareAndSet(false, true)) return Entry.ALREADY_RUNNING
        _busy.value = true
        return Entry.ENTERED
    }

    fun leave() {
        held.set(false)
        _busy.value = false
    }

    companion object {
        /** The bulk tool is working: its worker converts, its samples are being made, or Undo all is on. */
        fun bulkBusy(running: Boolean, estimating: Boolean, undoing: Boolean): Boolean = running || estimating || undoing
    }
}

/** The process-wide gate. */
object SingleGate {
    val gate = RunGate()
}
