package com.markfoundry.gallery.convert

/**
 * The id changes applied to albums of the user's own in this process, in order (review b46, P2 2). An Undo held while a
 * conversion moves a photo to its HEIC (a merge's, a deleted album's) takes a [mark] when it is made and, when it runs,
 * the changes [since] then ([AlbumRemap]), so it puts back the photo as it is now, not the JPG in Trash. Recording runs
 * with the albums write under one lock ([recording]) and an Undo reads under the same lock, so it never sees one without
 * the other. In memory only: an Undo does not outlive the process. Changes older than [MAX_AGE_MS] are forgotten (an Undo
 * lasts seconds).
 */
class AlbumIdJournal(private val now: () -> Long = System::currentTimeMillis) {
    private val times = ArrayDeque<Long>()
    private val changes = ArrayDeque<IdChange>()
    private var forgotten = 0L

    @Synchronized
    fun mark(): Long = forgotten + changes.size

    /** Records [made], then runs [write] (the albums store's update), both under the journal's lock. */
    @Synchronized
    fun <T> recording(made: List<IdChange>, write: () -> T): T {
        val t = now()
        while (times.isNotEmpty() && t - times.first() > MAX_AGE_MS) {
            times.removeFirst()
            changes.removeFirst()
            forgotten++
        }
        for (c in made) {
            times.addLast(t)
            changes.addLast(c)
        }
        return write()
    }

    /** Runs [block] with the changes recorded since [mark], under the journal's lock. */
    @Synchronized
    fun <T> since(mark: Long, block: (List<IdChange>) -> T): T = block(changes.drop((mark - forgotten).coerceIn(0, changes.size.toLong()).toInt()))

    companion object {
        const val MAX_AGE_MS = 10 * 60_000L

        /** The process's one: the albums store's remap records into it ([BuiltInRemaps]), the album hub's Undos read it. */
        val shared = AlbumIdJournal()
    }
}
