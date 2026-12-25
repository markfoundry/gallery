package com.markfoundry.gallery.data

import java.time.ZoneId

/**
 * One photo or video as the library index keeps it: what MediaStore said (raw, not yet resolved), its
 * `generation_modified`, the date parsed from its name, and the EXIF date the index read for it. [item] turns it into
 * the [MediaItem] the screens use, exactly as [MediaSource] would for the same row.
 */
data class IndexRow(
    val id: Long,
    val isVideo: Boolean,
    val mime: String,
    val name: String,
    /** DATE_TAKEN as stored, 0 when empty. */
    val takenMs: Long,
    val addedSec: Long,
    val modifiedSec: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val bucket: String,
    val relativePath: String,
    val favorite: Boolean,
    val expiresSec: Long,
    /** MediaStore's `generation_modified`: grows with every insert or change of this row. */
    val generation: Long,
    val nameDate: NameDate? = DateResolver.nameDate(name),
    val exif: ExifDate = ExifDate.UNCHECKED,
    /** MEDIA_TYPE_NONE in MediaStore ([MediaQuery]): the item is reached through the Files table. */
    val untyped: Boolean = false,
    /**
     * Kept so the sync sees the same rows as MediaStore's id pass, but never shown: an untyped row in a hidden folder
     * ([HiddenFolders]) or one that is not a photo or video.
     */
    val hidden: Boolean = false,
) {
    /**
     * [setMs]: the date the user set in Photos for this file ([DateOverrides]), ranked first; [setEstimated]: it was
     * shifted from an estimate ([DateSource.SET_ESTIMATE]).
     */
    fun item(nowMs: Long, zone: ZoneId, setMs: Long? = null, setEstimated: Boolean = false): MediaItem {
        val date = DateResolver.resolve(takenMs, nameDate, exif, modifiedSec, addedSec, nowMs, zone, setMs, setEstimated)
        return MediaItem(
            id = id, isVideo = isVideo, mime = mime, name = name, takenMs = date.millis, dateSource = date.source,
            sizeBytes = sizeBytes, width = width, height = height, durationMs = durationMs, bucket = bucket,
            relativePath = relativePath, favorite = favorite, expiresSec = expiresSec, addedSec = addedSec, modifiedSec = modifiedSec,
            untyped = untyped,
        )
    }

    /** The same file as [other] (same bytes as far as MediaStore can tell): what was read from its EXIF still holds. */
    fun sameFile(other: IndexRow): Boolean = modifiedSec == other.modifiedSec && sizeBytes == other.sizeBytes

    /** This row as MediaStore gave it, without what the app worked out (for comparing with a fresh read). */
    fun fromStore(): IndexRow = if (exif == ExifDate.UNCHECKED) this else copy(exif = ExifDate.UNCHECKED)
}

/** One external volume: MediaStore's version (changes when its database is rebuilt) and its generation. */
data class VolumeStamp(val name: String, val version: String, val generation: Long)

/** What a saved index was built from: the access level, every volume's stamp, and the file-name rules. */
data class IndexMeta(val access: Access, val volumes: List<VolumeStamp>, val rules: Int = DateResolver.NAME_RULES_VERSION)

/** Every live row's id with its `generation_modified`, in one light pass. */
class IdGenerations(val ids: LongArray, val generations: LongArray) {
    val size: Int get() = ids.size
}

/**
 * The media store as the index reads it: MediaStore on the phone ([MediaStoreProvider]), a fake in tests. Every read
 * covers the same rows (photos and videos, not trashed, not pending). A call that fails returns null; it never
 * returns an empty answer for a store it could not read.
 */
interface MediaProvider {
    /** Every external volume's stamp, read before the rows it describes; null when the store will not say. */
    fun volumes(): List<VolumeStamp>?

    /**
     * Every row, roughly newest first. [onWindow] gets the first [window] rows once (so a first build can show them),
     * [onProgress] how many were read of how many.
     */
    fun readAll(window: Int, onWindow: (List<IndexRow>) -> Unit, onProgress: (read: Int, total: Int) -> Unit): List<IndexRow>?

    fun generations(): IdGenerations?

    /** The rows among [ids] that are still there. */
    fun rows(ids: LongArray): List<IndexRow>?
}

/** What a store holds: the rows and what they were built from. */
class SavedIndex(val rows: List<IndexRow>, val meta: IndexMeta)

/**
 * Where the index is kept between runs ([SqliteIndexStore] on the phone). Every write is all or nothing, rows and meta
 * together. Any failure throws; the index then rebuilds from MediaStore.
 */
interface IndexStore {
    /** The saved index, or null when there is none. */
    fun load(): SavedIndex?

    fun replace(rows: Collection<IndexRow>, meta: IndexMeta)

    fun apply(upserts: Collection<IndexRow>, deletes: Collection<Long>, meta: IndexMeta)

    /** Writes the EXIF columns of [rows] (rows no longer there are skipped). */
    fun updateExif(rows: Collection<IndexRow>)

    /** Deletes everything, including the file. Never throws. */
    fun clear()

    /** Bytes on disk. */
    fun sizeBytes(): Long
}

/**
 * A cheap fingerprint of a set of rows: how many, a checksum of their ids and one of their MediaStore content. Two
 * reads of the same library give the same check in any order.
 */
data class IndexCheck(val count: Int, val idSum: Long, val contentSum: Long) {
    companion object {
        fun of(rows: Collection<IndexRow>): IndexCheck {
            var ids = 0L
            var content = 0L
            for (r in rows) {
                ids += mix(r.id)
                content += mix(r.fromStore().hashCode().toLong() xor (r.id shl 32))
            }
            return IndexCheck(rows.size, ids, content)
        }

        /** SplitMix64's finaliser: spreads the bits so that sums of different sets rarely collide. */
        fun mix(v: Long): Long {
            var z = v + -0x61c8864680b583ebL
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
    }
}
