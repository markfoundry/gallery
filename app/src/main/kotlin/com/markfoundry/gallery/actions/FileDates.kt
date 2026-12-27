package com.markfoundry.gallery.actions

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.data.DateKey
import com.markfoundry.gallery.data.MediaItem
import java.io.File
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/** Where a new date (or a removed location) goes (owner request 12-25). */
enum class DateSaveMode {
    /** Kept by Photos in its own file; the photo is not changed (the default). */
    PHOTOS_ONLY,

    /** Into the original file (EXIF), or for types without EXIF here into Android's library row only. */
    WRITE_FILE,

    /** A new copy carries it; the original and its date stay. */
    COPY,
}

/** How "Write to the file" reaches a file of a type: its EXIF, or only Android's library row (DATE_TAKEN). */
enum class DateWriteWay { EXIF, LIBRARY_ONLY }

object DateFileRules {
    /** The types ExifInterface writes back. HEIC, AVIF, GIF and videos get their library row changed only. */
    private val EXIF = setOf("image/jpeg", "image/jpg", "image/png", "image/webp")

    fun way(item: MediaItem): DateWriteWay = if (!item.isVideo && item.mime.lowercase(Locale.ROOT) in EXIF) DateWriteWay.EXIF else DateWriteWay.LIBRARY_ONLY
}

/** A new item a write added next to an original: enough to give it a date in Photos and to move it to Trash. */
data class NewCopy(val id: Long, val isVideo: Boolean, val name: String, val relativePath: String, val sizeBytes: Long) {
    val key: DateKey get() = DateKey(id, relativePath, name, sizeBytes)
}

/** What writing dates needs from the phone (MediaStore, ExifInterface, the replace protocol), or a fake in tests. */
interface DatePort {
    val canManage: Boolean

    /** One system dialog for all of [items]: true allowed, false refused, null when it could not be shown. */
    suspend fun ask(items: List<MediaItem>): Boolean?

    /** A new empty file in the app's cache for one item's work; the caller deletes it. */
    fun temp(): File

    fun copyOriginal(item: MediaItem, to: File): Boolean

    /** The date tags [file] holds now ([ExifDateTags.ALL], missing ones absent). */
    fun readTags(file: File): Map<String, String>

    /** Rewrites [file]'s EXIF with [tags] set (null removes a tag): the way for tags that cannot be patched in place. */
    fun rewriteTags(file: File, tags: Map<String, String?>): Boolean

    /** The image data's hash, the part a date write must never change (JPEG), or null when it is not checked. */
    fun pixelKey(file: File, mime: String): String?

    /**
     * [file] over [item]'s original by the replace protocol ([ReplaceEngine]), without a backup kept, never asking. [basedOn] is the
     * fingerprint of the bytes [file] was made from: the write is refused when the photo holds anything else by then.
     */
    suspend fun replace(item: MediaItem, file: File, basedOn: Fingerprint): ReplaceOutcome

    /** Android's DATE_TAKEN for [item] now, null when it has none. */
    fun dateTaken(item: MediaItem): Long?

    /**
     * Sets DATE_TAKEN ([ms], null clears it) and reads it back: false when Android kept its own. Throws SecurityException
     * when the app may not change the item yet.
     */
    fun setDateTaken(item: MediaItem, ms: Long?): Boolean

    /** [file] as a new item next to [item] named [name], with DATE_TAKEN [ms]; null when it could not be added. */
    fun insertCopy(item: MediaItem, file: File, name: String, ms: Long): NewCopy?
}

/** How to put one change back. */
sealed interface DateUndo {
    /** The file's date tags before the write; null for a tag it did not have. */
    data class Tags(val item: MediaItem, val before: Map<String, String?>) : DateUndo

    /** Android's DATE_TAKEN before the write. */
    data class Library(val item: MediaItem, val before: Long?) : DateUndo

    /** A copy that was made: Undo moves it to Trash. */
    data class Copy(val copy: NewCopy) : DateUndo
}

/**
 * How a date write over a selection went. [written]: originals that took the date (their file, or their library row
 * when [DateFileRules.way] is LIBRARY_ONLY, counted again in [libraryOnly]). [copies]: new items with the date;
 * [copyDates]: those whose type keeps no date here, whose date Photos keeps instead. [kept]: items Android would not
 * take the date for: kept in Photos only. [stopped]: Cancel part way. [declined] and [couldNotAsk]: the system's
 * dialog said no or could not be shown, so those items are as they were.
 */
data class DateWriteOutcome(
    val mode: DateSaveMode,
    val total: Int,
    val written: List<MediaItem> = emptyList(),
    val libraryOnly: Int = 0,
    val copies: List<NewCopy> = emptyList(),
    val copyDates: List<Pair<NewCopy, Long>> = emptyList(),
    val kept: List<Pair<MediaItem, Long>> = emptyList(),
    val failed: Int = 0,
    val declined: Int = 0,
    val couldNotAsk: Int = 0,
    val stopped: Boolean = false,
    val undo: List<DateUndo> = emptyList(),
)

/** How an Undo of a date write went: [restored] items put back, [failed] not. */
data class DateUndoOutcome(val restored: Int, val failed: Int, val copies: List<NewCopy>)

/**
 * "Write to the file" and "Save a copy with this date" for one photo or a selection (owner request 12-25), off the main
 * thread on [io], one item at a time so Cancel ([stop], between items) stops it where it is; what was done stays done
 * and can be undone.
 * - Write to the file, JPEG, PNG and WebP: a copy of the original gets the new date in every date tag it holds and in
 *   DateTimeOriginal and its offset ([ExifDateTags.forFile]), in the file's own offset when it has one, else the phone's
 *   ([ExifDateTags.zoneOf]), ([ExifDatePatch] in place when the tags are there, else a rewrite), is checked (the tags read
 *   back, a JPEG's image data is unchanged), then replaces the original by [ReplaceEngine]'s protocol: backup, verified
 *   write, the old bytes put back on any failure. The backup is not kept: Undo writes the old values of exactly those tags
 *   back the same way (and DateTime's, for a file the write gave its first DateTimeOriginal), so a file changed in place is back
 *   byte for byte (one the write had to rewrite gets its old values back, not its old layout).
 * - HEIC, AVIF, GIF and videos: only DATE_TAKEN in Android's library changes (the file keeps its own date). When
 *   Android will not take it, the item keeps the date in Photos only instead ([DateWriteOutcome.kept]).
 * - Save a copy: the copy is written with the date and added next to the original; the original is not touched.
 * - Without media management the system is asked ONCE for all the items first (in groups of [FolderTransfer.ASK_GROUP]
 *   only when one request cannot hold them); with it, items it refuses are asked for together at the end.
 */
class FileDates(private val port: DatePort, private val io: CoroutineContext) {
    private enum class Result { DONE, FAILED, NEEDS_ACCESS, DECLINED, KEPT }

    suspend fun write(
        plan: List<Pair<MediaItem, Long>>,
        mode: DateSaveMode,
        zone: ZoneId,
        stop: () -> Boolean = { false },
        progress: (Int) -> Unit = {},
    ): DateWriteOutcome {
        require(mode != DateSaveMode.PHOTOS_ONLY) { "FileDates.write: ${AppInfo.NAME} only is the date store's, not a file write" }
        val written = ArrayList<MediaItem>()
        val copies = ArrayList<NewCopy>()
        val copyDates = ArrayList<Pair<NewCopy, Long>>()
        val kept = ArrayList<Pair<MediaItem, Long>>()
        val undo = ArrayList<DateUndo>()
        var libraryOnly = 0
        var failed = 0
        var declined = 0
        var notAsked = 0
        var done = 0
        var todo = plan

        fun record(item: MediaItem, ms: Long, r: Pair<Result, DateUndo?>) {
            when (r.first) {
                Result.DONE -> when (val u = r.second) {
                    is DateUndo.Copy -> {
                        copies += u.copy
                        if (DateFileRules.way(item) == DateWriteWay.LIBRARY_ONLY) copyDates += u.copy to ms
                        undo += u
                    }
                    is DateUndo.Library -> {
                        written += item
                        libraryOnly++
                        undo += u
                    }
                    is DateUndo.Tags -> {
                        written += item
                        undo += u
                    }
                    null -> written += item
                }
                Result.KEPT -> kept += item to ms
                Result.FAILED -> failed++
                Result.DECLINED -> declined++
                Result.NEEDS_ACCESS -> Unit
            }
        }

        // Without media management, one dialog for everything before any work.
        if (mode == DateSaveMode.WRITE_FILE && !port.canManage && plan.isNotEmpty()) {
            val (allowed, no, unasked) = askAll(plan.map { it.first }, stop)
            declined += no.size
            notAsked += unasked.size
            todo = plan.filter { it.first.id in allowed }
        }
        val refused = ArrayList<Pair<MediaItem, Long>>()
        var stopped = false
        withContext(io) {
            for ((item, ms) in todo) {
                if (stop()) {
                    stopped = true
                    break
                }
                val r = one(item, ms, mode, zone)
                if (r.first == Result.NEEDS_ACCESS) refused += item to ms else record(item, ms, r)
                progress(++done)
            }
        }
        if (refused.isNotEmpty() && !stopped) {
            when (port.ask(refused.map { it.first })) {
                true -> withContext(io) {
                    for ((item, ms) in refused) {
                        if (stop()) {
                            stopped = true
                            break
                        }
                        val r = one(item, ms, mode, zone)
                        record(item, ms, if (r.first == Result.NEEDS_ACCESS) Result.FAILED to null else r)
                    }
                }
                false -> declined += refused.size
                null -> notAsked += refused.size
            }
        }
        return DateWriteOutcome(
            mode, plan.size, written, libraryOnly, copies, copyDates, kept, failed, declined, notAsked, stopped, undo,
        )
    }

    /** Puts every change of [undo] back: old tag values written by the same protocol, the old DATE_TAKEN, copies listed for Trash. */
    suspend fun undo(undo: List<DateUndo>, zone: ZoneId): DateUndoOutcome {
        val copies = undo.filterIsInstance<DateUndo.Copy>().map { it.copy }
        val rest = undo.filterNot { it is DateUndo.Copy }
        val items = rest.map { u -> if (u is DateUndo.Tags) u.item else (u as DateUndo.Library).item }
        var todo = rest
        var failed = 0
        if (!port.canManage && items.isNotEmpty()) {
            val (allowed, no, unasked) = askAll(items) { false }
            failed += no.size + unasked.size
            todo = rest.filter { u -> (if (u is DateUndo.Tags) u.item else (u as DateUndo.Library).item).id in allowed }
        }
        var restored = 0
        val refused = ArrayList<DateUndo>()
        withContext(io) {
            for (u in todo) {
                when (undoOne(u, zone)) {
                    Result.DONE -> restored++
                    Result.NEEDS_ACCESS -> refused += u
                    else -> failed++
                }
            }
        }
        if (refused.isNotEmpty()) {
            val allowed = port.ask(refused.map { u -> if (u is DateUndo.Tags) u.item else (u as DateUndo.Library).item }) == true
            withContext(io) {
                for (u in refused) if (allowed && undoOne(u, zone) == Result.DONE) restored++ else failed++
            }
        }
        return DateUndoOutcome(restored, failed, copies)
    }

    /** One system dialog for [items] (in groups only when one request cannot hold them): who may be written, who said no, who was never asked. */
    private suspend fun askAll(items: List<MediaItem>, stop: () -> Boolean): Triple<Set<Long>, List<MediaItem>, List<MediaItem>> {
        when (port.ask(items)) {
            true -> return Triple(items.mapTo(HashSet()) { it.id }, emptyList(), emptyList())
            false -> return Triple(emptySet(), items, emptyList())
            null -> if (items.size <= FolderTransfer.ASK_GROUP) return Triple(emptySet(), emptyList(), items)
        }
        val allowed = HashSet<Long>()
        val groups = items.chunked(FolderTransfer.ASK_GROUP)
        for ((i, group) in groups.withIndex()) {
            if (stop()) return Triple(allowed, emptyList(), groups.drop(i).flatten())
            when (port.ask(group)) {
                true -> group.mapTo(allowed) { it.id }
                false -> return Triple(allowed, groups.drop(i).flatten(), emptyList())
                null -> return Triple(allowed, emptyList(), groups.drop(i).flatten())
            }
        }
        return Triple(allowed, emptyList(), emptyList())
    }

    private suspend fun one(item: MediaItem, ms: Long, mode: DateSaveMode, zone: ZoneId): Pair<Result, DateUndo?> = try {
        val way = DateFileRules.way(item)
        when {
            mode == DateSaveMode.COPY -> copy(item, ms, way, zone)
            way == DateWriteWay.EXIF -> intoFile(item, { now -> ExifDateTags.forFile(ms, ExifDateTags.zoneOf(now, zone), now) }, record = true)
            else -> intoLibrary(item, ms)
        }
    } catch (e: SecurityException) {
        Result.NEEDS_ACCESS to null
    } catch (e: Exception) {
        Result.FAILED to null
    }

    private suspend fun undoOne(u: DateUndo, zone: ZoneId): Result = try {
        when (u) {
            is DateUndo.Tags -> intoFile(u.item, { u.before }, record = false).first
            is DateUndo.Library -> if (port.setDateTaken(u.item, u.before)) Result.DONE else Result.FAILED
            is DateUndo.Copy -> Result.DONE
        }
    } catch (_: SecurityException) {
        Result.NEEDS_ACCESS
    } catch (_: Exception) {
        Result.FAILED
    }

    /**
     * The tags [tagsFor] gives for the file's own (its offset is kept) into a copy of the original, checked, then over
     * the original. [record]: return the old values for Undo.
     */
    private suspend fun intoFile(item: MediaItem, tagsFor: (Map<String, String>) -> Map<String, String?>, record: Boolean): Pair<Result, DateUndo?> =
        // The photo stays locked from the read of its bytes to the end of the write: a turn in between would be written over by bytes cut from the
        // photo as it was before it.
        PhotoWriteLocks.withLock(item.id) { intoFileLocked(item, tagsFor, record) }

    private suspend fun intoFileLocked(item: MediaItem, tagsFor: (Map<String, String>) -> Map<String, String?>, record: Boolean): Pair<Result, DateUndo?> {
        val temp = port.temp()
        try {
            if (!port.copyOriginal(item, temp)) return Result.FAILED to null
            val basedOn = Fingerprint.of(temp)
            val (now, madeUp) = ownTags(temp)
            val tags = tagsFor(now)
            // Undo puts back exactly the tags this write changes, each to what it was (null: it was not there). A file without DateTimeOriginal
            // gets one, and from then on ExifInterface reports it as DateTime too: Undo names DateTime as well, as it really was, or its rewrite
            // would write the date being undone into the file.
            val changed = if (ExifDateTags.ORIGINAL in now) tags.keys else tags.keys + ExifDateTags.DATE_TIME
            val before = changed.associateWith { now[it] }
            if (record && ExifDateTags.holds(now, tags)) return Result.DONE to null
            if (!tagged(temp, item.mime, tags, madeUp)) return Result.FAILED to null
            return when (val r = port.replace(item, temp, basedOn)) {
                is ReplaceOutcome.Replaced -> Result.DONE to (if (record) DateUndo.Tags(item, before) else null)
                ReplaceOutcome.NeedsAccess -> Result.NEEDS_ACCESS to null
                ReplaceOutcome.Declined -> Result.DECLINED to null
                is ReplaceOutcome.Failed -> Result.FAILED to null
            }
        } finally {
            temp.delete()
        }
    }

    private fun intoLibrary(item: MediaItem, ms: Long): Pair<Result, DateUndo?> {
        val before = port.dateTaken(item)
        return if (port.setDateTaken(item, ms)) Result.DONE to DateUndo.Library(item, before) else Result.KEPT to null
    }

    private fun copy(item: MediaItem, ms: Long, way: DateWriteWay, zone: ZoneId): Pair<Result, DateUndo?> {
        val temp = port.temp()
        try {
            if (!port.copyOriginal(item, temp)) return Result.FAILED to null
            if (way == DateWriteWay.EXIF) {
                val (now, madeUp) = ownTags(temp)
                if (!tagged(temp, item.mime, ExifDateTags.forFile(ms, ExifDateTags.zoneOf(now, zone), now), madeUp)) return Result.FAILED to null
            }
            val copy = port.insertCopy(item, temp, CopyNames.copy(item.name), ms) ?: return Result.FAILED to null
            return Result.DONE to DateUndo.Copy(copy)
        } finally {
            temp.delete()
        }
    }

    /**
     * The date tags [file] holds ([DatePort.readTags]), and whether the port made its DateTime up: ExifInterface reports DateTimeOriginal as
     * DateTime for a file that has none, and writes it into any file it rewrites. A JPEG's own EXIF block says whether the entry is there
     * ([ExifDatePatch.hasDateTime]); a made-up one is left out here and removed by a rewrite ([tagged]). A PNG's or a WebP's cannot be told.
     */
    private fun ownTags(file: File): Pair<Map<String, String>, Boolean> {
        val read = port.readTags(file)
        val dateTime = read[ExifDateTags.DATE_TIME] ?: return read to false
        val madeUp = dateTime == read[ExifDateTags.ORIGINAL] && FileSource(file).use { ExifDatePatch.hasDateTime(it) } == false
        return (if (madeUp) read - ExifDateTags.DATE_TIME else read) to madeUp
    }

    /**
     * Sets [tags] in [file]: in place when every one can be ([ExifDatePatch]), else by a rewrite. True only when they
     * read back exactly and the image data did not change. [madeUp]: the DateTime the port reads is not in the file ([ownTags]), so a
     * rewrite that does not set one removes it (it would write it in).
     */
    private fun tagged(file: File, mime: String, tags: Map<String, String?>, madeUp: Boolean): Boolean {
        val pixels = port.pixelKey(file, mime)
        val full = tags.values.all { it != null }
        @Suppress("UNCHECKED_CAST")
        val patches = if (full) FileSource(file).use { ExifDatePatch.plan(it, tags as Map<String, String>) } else null
        val ok = if (patches != null) {
            applyPatches(file, patches)
            true
        } else {
            port.rewriteTags(file, if (madeUp && ExifDateTags.DATE_TIME !in tags) tags + (ExifDateTags.DATE_TIME to null) else tags)
        }
        return ok && ExifDateTags.holds(port.readTags(file), tags) && port.pixelKey(file, mime) == pixels
    }
}
