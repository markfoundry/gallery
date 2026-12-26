package com.markfoundry.gallery.ml.ocr

import com.markfoundry.gallery.data.TextCounts
import com.markfoundry.gallery.data.TextIndexStore
import com.markfoundry.gallery.data.TextRecord
import com.markfoundry.gallery.domain.TextSnapshot
import com.markfoundry.gallery.ml.ArgbImage
import com.markfoundry.gallery.ml.LibraryView
import com.markfoundry.gallery.ml.PhotoDecoder
import com.markfoundry.gallery.ml.PhotoMarker
import com.markfoundry.gallery.ml.Pt
import com.markfoundry.gallery.ml.ScanItem
import com.markfoundry.gallery.ml.ScanLibrary

/** The index in maps, for the scanner and search tests. */
class InMemoryTextStore : TextIndexStore {
    val records = LinkedHashMap<Long, TextRecord>()
    val missing = HashMap<Long, Long>()
    var cleared = false

    override fun markers(): Map<Long, PhotoMarker> = records.mapValues { (id, r) -> PhotoMarker(id, r.version, r.lines, r.failed) }
    override fun missingSince(): Map<Long, Long> = HashMap(missing)
    override fun put(records: List<TextRecord>) {
        for (r in records) {
            this.records[r.photoId] = r
            missing.remove(r.photoId)
        }
    }
    override fun forget(ids: Collection<Long>) {
        for (id in ids) {
            records.remove(id)
            missing.remove(id)
        }
    }
    override fun setMissing(since: Map<Long, Long>) {
        missing.clear()
        missing.putAll(since.filterKeys { it in records })
    }
    override fun snapshot(): TextSnapshot {
        val rows = records.values.filter { it.norm.isNotEmpty() }.sortedBy { it.photoId }
        return TextSnapshot(rows.map { it.photoId }.toLongArray(), rows.map { it.norm }.toTypedArray())
    }
    override fun raw(ids: Collection<Long>): Map<Long, String> = ids.mapNotNull { id -> records[id]?.let { id to it.raw } }.toMap()
    override fun counts() = TextCounts(records.size, records.values.count { it.norm.isNotEmpty() })
    override fun clear() {
        records.clear()
        missing.clear()
        cleared = true
    }
    override fun sizeBytes(): Long = records.values.sumOf { it.raw.length * 2L + it.norm.length * 2L }
}

/** A library of [items] (id to version), newest first; [seen] adds ids that exist but are not scannable (Trash, hidden). */
class FakeLibrary(
    var items: List<ScanItem>,
    var seen: Set<Long> = emptySet(),
    var access: Boolean = true,
    var readable: Boolean = true,
) : ScanLibrary {
    override fun hasAccess() = access
    override fun view(): LibraryView? = if (!readable) null else LibraryView(items, items.map { it.photoId }.toSet() + seen, full = true, anyLive = items.isNotEmpty())
}

class FakeDecoder(private val unreadable: Set<Long> = emptySet()) : PhotoDecoder {
    val decoded = ArrayList<Long>()

    /** The images given back for reuse (the real decoder's pixel pool). */
    val recycled = ArrayList<ArgbImage>()
    val handedOut = ArrayList<ArgbImage>()
    override fun decode(photoId: Long): ArgbImage? {
        decoded += photoId
        return if (photoId in unreadable) null else ArgbImage(8, 8, IntArray(64)).also { handedOut += it }
    }

    override fun recycle(image: ArgbImage) {
        recycled += image
    }
}

/** A recogniser that says [text] for each photo id (null: no text), counting what it was asked. */
class FakeRecognizer(private val text: (Int) -> String?) : TextRecognizer {
    var fail: (Int) -> Throwable? = { null }
    var cancelAt = -1
    var calls = 0
    var closed = false
    override fun recognize(image: ArgbImage, cancelled: () -> Boolean): OcrResult? {
        val n = calls++
        fail(n)?.let { throw it }
        if (n == cancelAt) return null
        val t = text(n) ?: return OcrResult(emptyList())
        return OcrResult(t.split('\n').mapIndexed { i, line ->
            OcrLine(line, Quad(Pt(0.1f, 0.1f + 0.1f * i), Pt(0.9f, 0.1f + 0.1f * i), Pt(0.9f, 0.18f + 0.1f * i), Pt(0.1f, 0.18f + 0.1f * i)), 0.9f)
        })
    }
    override fun close() {
        closed = true
    }
}
