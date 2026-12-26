package com.markfoundry.gallery.ml.cutout

/** A photo as the cache knows it: its id, when it was last modified and its size, so an edited or replaced file is never answered from an old matte. */
data class SubjectKey(val id: Long, val modifiedSec: Long, val sizeBytes: Long)

/**
 * The last few answers of the model, so a second press on the same photo, a lift followed by the Cut out screen, or a press after the
 * photo was looked at in the background costs nothing. Holds up to [capacity] photos' whole-photo matte (320 x 320 floats, 0.4 MB) and,
 * for each, up to [picksPerPhoto] picked subjects with their pass-2 layers (up to 0.8 MB each): about 10 MB at the most. Least recently
 * used goes first. Nothing here is written anywhere; [clear] empties it (the viewer closing).
 */
class SubjectCache(private val capacity: Int = CAPACITY, private val picksPerPhoto: Int = PICKS) {
    private class Entry(val pass1: CutoutResult) {
        val picks = object : LinkedHashMap<Int, CutoutResult>(4, 0.75f, true) {}
    }

    private val entries = LinkedHashMap<SubjectKey, Entry>(4, 0.75f, true)

    @Synchronized
    fun pass1(key: SubjectKey): CutoutResult? = entries[key]?.pass1

    @Synchronized
    fun putPass1(key: SubjectKey, result: CutoutResult) {
        entries[key] = Entry(result)
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    /** The picked subject [label] of photo [key], or null. */
    @Synchronized
    fun subject(key: SubjectKey, label: Int): CutoutResult? = entries[key]?.picks?.get(label)

    @Synchronized
    fun putSubject(key: SubjectKey, label: Int, result: CutoutResult) {
        val entry = entries[key] ?: return
        entry.picks[label] = result
        while (entry.picks.size > picksPerPhoto) entry.picks.remove(entry.picks.keys.first())
    }

    @Synchronized
    fun clear() = entries.clear()

    @get:Synchronized
    val size: Int get() = entries.size

    companion object {
        /** Three photos: the one on screen and its neighbours (the owner's number). */
        const val CAPACITY = 3

        /** Subjects per photo: a person pressing about on one picture. Taste. */
        const val PICKS = 3
    }
}
