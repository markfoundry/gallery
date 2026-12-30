package com.markfoundry.gallery.convert

/**
 * The id changes applied to albums of the user's own in this process: one batch per write of the albums store's remap,
 * in order (review b46, P2 2). An Undo held while a conversion moves a photo to its HEIC (a merge's, a deleted album's)
 * takes a [mark] before its own write and, when it runs, the batches [since] then, applied one after another as the store
 * applied them ([AlbumRemap]): it puts back the photo as it is now, and a conversion rolled back meanwhile cancels out
 * (review 2, P2 1). Recording runs with the albums write under one lock ([recording]) and an Undo reads under the same
 * lock, so it never sees one without the other. In memory only: an Undo does not outlive the process. Batches older than
 * [MAX_AGE_MS] are forgotten; an Undo that needed one is told so ([since] gives null) and does nothing (review 2, P3 1:
 * a deleted album's Undo can wait until its album screen is shown again).
 */
class AlbumIdJournal(private val now: () -> Long = System::currentTimeMillis) {
    private val times = ArrayDeque<Long>()
    private val batches = ArrayDeque<List<IdChange>>()
    private var forgotten = 0L

    @Synchronized
    fun mark(): Long = forgotten + batches.size

    /** Records [made] as one batch, then runs [write] (the albums store's update), both under the journal's lock. */
    @Synchronized
    fun <T> recording(made: List<IdChange>, write: () -> T): T {
        val t = now()
        while (times.isNotEmpty() && t - times.first() > MAX_AGE_MS) {
            times.removeFirst()
            batches.removeFirst()
            forgotten++
        }
        if (made.isNotEmpty()) {
            times.addLast(t)
            batches.addLast(made)
        }
        return write()
    }

    /** Runs [block] with the batches recorded since [mark], oldest first, under the journal's lock; null, and [block] not run, once one of them was forgotten. */
    @Synchronized
    fun <T> since(mark: Long, block: (List<List<IdChange>>) -> T): T? = if (mark < forgotten) null else block(batches.drop((mark - forgotten).toInt()))

    companion object {
        const val MAX_AGE_MS = 10 * 60_000L

        /** The process's one: the albums store's remap records into it ([BuiltInRemaps]), the album hub's Undos read it. */
        val shared = AlbumIdJournal()
    }
}
