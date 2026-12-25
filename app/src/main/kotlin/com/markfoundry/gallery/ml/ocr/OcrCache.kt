package com.markfoundry.gallery.ml.ocr

/**
 * The last few photos the viewer has read, by photo and the time its file last changed, so paging back to a photo shows its
 * text at once and an edited photo is read again. Least recently used first out. Held in memory only; nothing is written.
 */
class OcrCache(private val capacity: Int = CAPACITY) {
    private data class Key(val id: Long, val modifiedSec: Long)

    private val entries = object : LinkedHashMap<Key, OcrResult>(capacity + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, OcrResult>) = size > capacity
    }

    @Synchronized
    fun get(id: Long, modifiedSec: Long): OcrResult? = entries[Key(id, modifiedSec)]

    @Synchronized
    fun put(id: Long, modifiedSec: Long, result: OcrResult) {
        entries[Key(id, modifiedSec)] = result
    }

    @Synchronized
    fun clear() = entries.clear()

    companion object {
        /** A result is a few kilobytes; 24 photos cover paging back and forth through a burst of screenshots. */
        const val CAPACITY = 24
    }
}
