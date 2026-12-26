package com.markfoundry.gallery.ml.cutout

/**
 * A photo as the cache knows it: its id, when it was last modified, its size and the app's own version of the file ([version]: the
 * app counts one up after every write it makes to a photo, so a Rotate that leaves the size as it was still gives a new key), so an
 * edited or replaced file is never answered from an old matte.
 */
data class SubjectKey(val id: Long, val modifiedSec: Long, val sizeBytes: Long, val version: Long = 0)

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

    /**
     * Asked before an answer is kept and again after it was put in, from any thread: false for a photo that is covered, gone from the
     * library or no longer as it was. The viewer's lift sets it (it knows the library and the veil), so what the Cut out screen
     * computes is held to the same rule; a page covered while an answer is being put in is caught by the second ask.
     */
    @Volatile
    var mayKeep: (SubjectKey) -> Boolean = { true }

    @Synchronized
    fun pass1(key: SubjectKey): CutoutResult? = entries[key]?.pass1

    /** Pass 1 of [key], but only if it was made on a picture of [width] x [height]: a photo turned since is a miss, whatever its key says. */
    @Synchronized
    fun pass1(key: SubjectKey, width: Int, height: Int): CutoutResult? = entries[key]?.pass1?.takeIf { it.width == width && it.height == height }

    @Synchronized
    fun has(key: SubjectKey): Boolean = key in entries

    /** Keeps [result] as pass 1 of [key]. The same answer kept again changes nothing (its picked subjects stay). */
    fun putPass1(key: SubjectKey, result: CutoutResult) = putIfAllowed(key) {
        if (entries[key]?.pass1 !== result) {
            entries[key] = Entry(result)
            while (entries.size > capacity) entries.remove(entries.keys.first())
        }
    }

    /** The picked subject [label] of photo [key], or null. */
    @Synchronized
    fun subject(key: SubjectKey, label: Int): CutoutResult? = entries[key]?.picks?.get(label)

    fun putSubject(key: SubjectKey, label: Int, result: CutoutResult) = putIfAllowed(key) {
        val entry = entries[key]
        if (entry != null) {
            entry.picks[label] = result
            while (entry.picks.size > picksPerPhoto) entry.picks.remove(entry.picks.keys.first())
        }
    }

    /** [put] under the lock, between two asks of [mayKeep] (asked outside the lock: it reads the library). */
    private inline fun putIfAllowed(key: SubjectKey, crossinline put: () -> Unit) {
        if (!mayKeep(key)) return
        synchronized(this) { put() }
        if (!mayKeep(key)) forget(key.id)
    }

    @Synchronized
    fun clear() = entries.clear()

    /** Everything kept for photo [id], whatever its key (the photo was covered, trashed or moved). */
    @Synchronized
    fun forget(id: Long) {
        entries.keys.removeAll { it.id == id }
    }

    /** Keeps only the photos [keep] says yes to. */
    @Synchronized
    fun retain(keep: (SubjectKey) -> Boolean) {
        entries.keys.removeAll { !keep(it) }
    }

    /** The photos kept now (a copy: the cache may change while it is read). */
    @Synchronized
    fun keys(): List<SubjectKey> = entries.keys.toList()

    @get:Synchronized
    val size: Int get() = entries.size

    companion object {
        /** Three photos: the one on screen and its neighbours (the owner's number). */
        const val CAPACITY = 3

        /** Subjects per photo: a person pressing about on one picture. Taste. */
        const val PICKS = 3
    }
}
