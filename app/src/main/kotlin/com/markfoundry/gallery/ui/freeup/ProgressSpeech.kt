package com.markfoundry.gallery.ui.freeup

/**
 * When the progress line of a check or a move is said aloud by a screen reader. The line changes at every item; saying each one would
 * talk over everything else, so it is said at the first sight, at every tenth of the way, at the end, and otherwise at most every few
 * seconds. Pure, so the rule is a test.
 */
object ProgressSpeech {
    /** The longest the line is left unsaid while it changes. */
    const val MIN_GAP_MS = 6_000L

    private const val MILESTONES = 10

    /**
     * Whether the line should be said now. [lastAtMs] is when it was last said (null: never), [lastFraction] how far it was then,
     * [fraction] how far it is now; both null when the end is not known.
     */
    fun shouldSpeak(lastAtMs: Long?, lastFraction: Float?, nowMs: Long, fraction: Float?): Boolean {
        if (lastAtMs == null) return true
        if (nowMs - lastAtMs >= MIN_GAP_MS) return true
        if (fraction == null) return false
        if (fraction >= 1f && (lastFraction ?: 0f) < 1f) return true
        return lastFraction == null || (fraction * MILESTONES).toInt() > (lastFraction * MILESTONES).toInt()
    }
}
