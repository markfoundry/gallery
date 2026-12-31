package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.isSet

/**
 * How long a run waits for the system's Trash (or Restore) dialog, and what the end of the wait means. The dialog may sit
 * unanswered (the phone slept with it up), so a wait that runs out says nothing about the answer: only an answer the
 * asking screen saw ([answeredSinceAsked]) lets a JPG that is not in Trash count as declined.
 */
class TrashWait(private val startMs: Long, private val timeoutMs: Long = TIMEOUT_MS, private val afterAnswerMs: Long = AFTER_ANSWER_MS) {
    enum class End(val settlesAsAnswered: Boolean) {
        /** Every JPG is where the request wanted it. */
        DONE(true),

        /** The dialog was answered and, a moment later, some JPGs are not in Trash: declined. */
        ANSWERED(true),

        /** No answer seen in time: nothing is known, the JPGs are left waiting. */
        WAITED_OUT(false),

        /** The owner stopped waiting. Nothing is known either. */
        CANCELLED(false),

        /** The screen that asks is gone, so no dialog was shown and none will answer: the JPGs stay with their stores. */
        NOT_ASKED(true),
    }

    private var answeredAt = 0L

    /** The end of the wait, or null to keep waiting. */
    fun poll(nowMs: Long, allThere: Boolean, answeredSinceAsked: Boolean, cancelled: Boolean): End? {
        if (allThere) return End.DONE
        if (cancelled) return End.CANCELLED
        if (answeredSinceAsked && answeredAt == 0L) answeredAt = nowMs
        if (answeredAt != 0L && nowMs - answeredAt >= afterAnswerMs) return End.ANSWERED
        if (nowMs - startMs >= timeoutMs) return if (answeredAt != 0L) End.ANSWERED else End.WAITED_OUT
        return null
    }

    companion object {
        const val TIMEOUT_MS = 120_000L
        const val AFTER_ANSWER_MS = 3_000L
    }
}

/**
 * What a conversion leaves to settle once the system's Trash dialog has been (or has not been) answered: the JPGs whose
 * stores already moved to the HEIC ([Step.REMAPPED]). A JPG in Trash is done. One that is not, after an answer, was
 * declined: its stores go back to it and only then does the date rule of a HEIC that stays apply (a reversal moves the
 * HEIC's date override back onto the JPG, so the date is set after it, never before). One that is not, with no answer
 * seen, is left exactly as it is: the dialog may still be up and an Allow later must find the stores on the HEIC.
 */
object SingleSettle {
    enum class Fate { TRASHED, GONE, DECLINED, PENDING }

    fun fateOf(inTrash: Boolean?, answered: Boolean): Fate = when {
        inTrash == true -> Fate.TRASHED
        inTrash == null -> Fate.GONE
        answered -> Fate.DECLINED
        else -> Fate.PENDING
    }

    interface Port {
        /** IS_TRASHED of the JPG's row; null when the row is gone. Throws when the library could not be read (the JPG then stays undecided). */
        fun inTrash(sourceId: Long): Boolean?

        /** Moves the stores back to the JPG; false when one did not take it back. */
        fun reverse(change: IdChange): Boolean

        /** The date rule of the photo's HEIC; [onJpg]: the JPG stayed beside it, so a date set in Photos is the HEIC's to keep too. */
        fun keepDate(e: Entry, onJpg: Boolean)

        /** The journal line that ends the photo: [fate] TRASHED or GONE (done) or DECLINED (the JPG stays). */
        fun finish(sourceId: Long, fate: Fate)
    }

    class Outcome(val trashed: List<Entry>, val declined: List<Entry>, val pending: List<Entry>, val stuck: List<Entry>)

    fun settle(waiting: List<Entry>, answered: Boolean, port: Port): Outcome {
        val trashed = ArrayList<Entry>()
        val declined = ArrayList<Entry>()
        val pending = ArrayList<Entry>()
        val stuck = ArrayList<Entry>()
        for (e in waiting) {
            val inTrash = try {
                port.inTrash(e.sourceId)
            } catch (_: Exception) {
                pending += e
                continue
            }
            when (fateOf(inTrash, answered)) {
                Fate.TRASHED, Fate.GONE -> {
                    port.keepDate(e, onJpg = false)
                    port.finish(e.sourceId, Fate.TRASHED)
                    trashed += e
                }
                Fate.PENDING -> pending += e
                Fate.DECLINED -> {
                    val change = e.remapChange()
                    if (change == null || port.reverse(change.reversed())) {
                        port.keepDate(e, onJpg = true)
                        port.finish(e.sourceId, Fate.DECLINED)
                        declined += e
                    } else {
                        stuck += e
                    }
                }
            }
        }
        return Outcome(trashed, declined, pending, stuck)
    }

    /**
     * The journal may be deleted only when no photo is undecided or half done: a HEIC row made but not published, one published
     * but not confirmed in every store, or one whose JPG still waits for Trash (unless the JPG was kept on purpose, so nothing
     * waits). Deleting it earlier loses the only record of a file the app made.
     */
    fun journalDone(entries: Collection<Entry>, fate: JpgFate): Boolean = entries.none { e ->
        when (e.step) {
            Step.INSERTED, Step.PUBLISHED -> true
            Step.REMAPPED -> fate == JpgFate.TRASH
            else -> false
        }
    }
}

/** The date a new file carries when its own bytes cannot (plan g: dates). */
object SingleDates {
    /** [ms] kept in Photos for the new file; [estimated]: the date is a guess (the file's times), not a capture date. */
    data class Keep(val ms: Long, val estimated: Boolean)

    /**
     * A converted photo's HEIC. A photo with no date of its own ([fileDated]) always keeps the old file's date. A date set in
     * Photos is moved to the HEIC by the stores when the JPG goes to Trash; when the JPG stays ([onJpg]) the stores stay on it,
     * so the HEIC needs the date kept too.
     */
    fun forConvert(source: DateSource, takenMs: Long, fileDated: Boolean, onJpg: Boolean): Keep? {
        if (takenMs <= 0) return null
        if (!fileDated && !(onJpg && source.isSet)) return null
        return Keep(takenMs, estimated = fileDated || source == DateSource.SET_ESTIMATE)
    }

    /**
     * A compressed copy. A capture date that went into the copy's EXIF needs nothing. The date of a file name is read again from
     * the copy's name (it keeps the stem), so it is not a guess to record. A date set in Photos, or one only the file's times gave,
     * or a camera date the EXIF could not carry, is kept; only the file's times (and an estimate set in Photos) are guesses, and an estimate
     * keeps its mark even when the EXIF carries the date.
     */
    fun forCopy(source: DateSource, takenMs: Long, exifCarried: Boolean): Keep? {
        if (takenMs <= 0) return null
        return when (source) {
            DateSource.FILENAME -> null
            DateSource.SET -> if (exifCarried) null else Keep(takenMs, estimated = false)
            DateSource.SET_ESTIMATE -> Keep(takenMs, estimated = true)
            DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN -> Keep(takenMs, estimated = true)
            DateSource.TAKEN -> if (exifCarried) null else Keep(takenMs, estimated = false)
        }
    }
}
