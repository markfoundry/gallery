package com.markfoundry.gallery.ml.cutout

/**
 * What the lift needs from outside, so the order of its steps can be tested with fakes: reading the photo, and the model. What the
 * model answers is computed first and **kept only afterwards** ([keepPass1], [keepSubject]), after the lift has looked again that the
 * page is not covered: a page covered while the model worked leaves nothing behind.
 */
interface LiftBackend<P : PixelSource> {
    /** The photo at the size the lift works at (at most 1600 px). */
    fun decode(): P

    /** Pass 1 of this photo is already kept: there is nothing for an early warm-up to do. */
    fun hasPass1(): Boolean

    /** Pass 1 for [preview]: from what is kept, else the model. Not kept. */
    fun matte(preview: P, cancelled: () -> Boolean): CutoutResult

    /** Keeps [pass1] for the next press. */
    fun keepPass1(pass1: CutoutResult)

    /** The part of [pass1] under [press] (the biggest one for null), or null. Needs no model. */
    fun choose(pass1: CutoutResult, press: PressPoint?): Int?

    /** Part [label] as a subject of its own (pass 2 on a crop when worth it): from what is kept, else the model. Not kept. */
    fun subject(pass1: CutoutResult, label: Int, preview: P, cancelled: () -> Boolean): CutoutResult

    /** Keeps [cut] as the subject [label]. */
    fun keepSubject(label: Int, cut: CutoutResult)

    /** The part under [press] and its cut-out, when both are already kept (no model, no photo to read); null otherwise. */
    fun cached(press: PressPoint?): CachedLift?
}

/** A subject that was lifted before and is still kept: its part and its cut-out (the same object as when it was kept). */
class CachedLift(val label: Int, val result: CutoutResult)

/** How a lift ended. */
sealed interface LiftOutcome<out P> {
    /** The page is covered (a blurred folder): nothing was read and the model never ran. */
    data object Covered : LiftOutcome<Nothing>

    /** There was no subject under the finger or near it. */
    data object NoSubject : LiftOutcome<Nothing>

    class Lifted<P>(val label: Int, val result: CutoutResult, val preview: P) : LiftOutcome<P>
}

/**
 * The order of the lift's steps and the rule that a covered page never reaches the decoder or the model. [covered] is asked before
 * the photo is read, before every model step and before the answer is handed back, because the app being left re-covers a page
 * while the work runs. Throws a cancellation (from [cancelled]) between the steps.
 */
class SubjectLifter<P : PixelSource>(private val covered: () -> Boolean, private val backend: LiftBackend<P>) {
    /**
     * Pass 1 only, ahead of the press (the finger has been down a while). The preview is handed to [keep] for the press to reuse;
     * neither it nor the answer is kept if the page is covered by then. False when nothing was done: a covered page, or pass 1 was
     * already kept (the press reads the photo itself).
     */
    fun warm(cancelled: () -> Boolean = Matte.NEVER, keep: (P) -> Unit = {}): Boolean {
        throwIfCancelled(cancelled)
        if (covered() || backend.hasPass1()) return false
        val preview = backend.decode()
        throwIfCancelled(cancelled)
        if (covered()) return false
        val pass1 = backend.matte(preview, cancelled)
        throwIfCancelled(cancelled)
        if (covered()) return false
        backend.keepPass1(pass1)
        keep(preview)
        return true
    }

    /** The subject under [press] when it was lifted before and is still kept: nothing is read and no model runs. Null for a covered page. */
    fun cached(press: PressPoint?): CachedLift? = if (covered()) null else backend.cached(press)

    /** The press: reads the photo, finds the part under [press] (null: the biggest) and cuts it out. */
    fun lift(press: PressPoint?, cancelled: () -> Boolean = Matte.NEVER): LiftOutcome<P> {
        throwIfCancelled(cancelled)
        if (covered()) return LiftOutcome.Covered
        val preview = backend.decode()
        throwIfCancelled(cancelled)
        if (covered()) return LiftOutcome.Covered
        val pass1 = backend.matte(preview, cancelled)
        throwIfCancelled(cancelled)
        if (covered()) return LiftOutcome.Covered
        backend.keepPass1(pass1)
        val label = backend.choose(pass1, press) ?: return LiftOutcome.NoSubject
        if (covered()) return LiftOutcome.Covered
        val cut = backend.subject(pass1, label, preview, cancelled)
        throwIfCancelled(cancelled)
        if (covered()) return LiftOutcome.Covered
        backend.keepSubject(label, cut)
        return LiftOutcome.Lifted(label, cut, preview)
    }
}
