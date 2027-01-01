package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/*
 * The contract between the cloud library's engine (backup/cloud/library, backup/cloud/restore) and its screens (ui/cloudlib):
 * interfaces and small types only, no Android type, so the screens are built and tested on fakes. Everything here is read-only on
 * the bucket. Ids are the 64 lower-case hex characters of an object's id (`o/<id>`): opaque, never logged.
 */

/** One visit of the Cloud library screen: the list, the thumbnails and the originals of the bucket that is the destination now. */
interface CloudLibrary {
    val state: StateFlow<LibraryState>

    /**
     * Reads (or reads again: Try again, "Use mobile data this time") the list in [scope], the screen's own: leaving the screen cancels it and
     * closes the connection that is open. [allowMetered] is the per-visit tap; without it nothing is fetched on mobile data.
     */
    fun read(scope: CoroutineScope, allowMetered: Boolean)

    /** The entry of [id] with its name and folder (Info, restore); null when the list does not name it. Names are read only through here. */
    suspend fun details(id: String): CloudEntry?

    /** The older copies of the file [id] is the newest of (same folder, name and bytes, written at another time), newest first; empty when there are none. */
    suspend fun olderCopies(id: String): List<CloudEntry>

    /** Info's "On this phone": where the file of [id] is on this phone, as far as it was checked. */
    suspend fun phonePlace(id: String): PhonePlace

    val thumbs: ThumbSource
    val originals: OriginalOpener

    /** "Clear saved copies": the saved list and the saved thumbnails of this phone are removed; the bucket is not touched. */
    suspend fun clearSaved()
}

/** What the library screen shows. [LibraryRows] in a state are the list to draw (the saved one, or what has arrived so far); null: nothing to draw. */
sealed interface LibraryState {
    /** The list this state shows now (saved, partial or complete), or null: what a viewer reads its facts from. */
    val rows: LibraryRows?

    /** Nothing asked yet. */
    data object Idle : LibraryState {
        override val rows: LibraryRows? get() = null
    }

    /**
     * Reading the list of the bucket: [done] of [total] parts (index segments) fetched; [total] is 0 while the bucket's own listing is read.
     * With [rows] the saved list is shown meanwhile ("Checking for new items"); without, "Reading the list of the bucket: N of M parts".
     * Select and Restore stay off until [Ready].
     */
    data class Reading(val done: Int, val total: Int, override val rows: LibraryRows?, val savedAtMs: Long = 0) : LibraryState

    /** The list is complete for this visit. [fresh]: it was checked against the bucket now; false: the saved one (the check could not be made). Empty rows: the empty state. */
    data class Ready(override val rows: LibraryRows, val health: LibraryHealth, val savedAtMs: Long, val fresh: Boolean) : LibraryState

    /** No network: the list saved on this phone at [savedAtMs], or null ("Connect to the internet to see what is in the bucket"). */
    data class Offline(override val rows: LibraryRows?, val savedAtMs: Long) : LibraryState

    /** On mobile data and not allowed this visit: nothing is fetched. [estimateBytes] is about what the list costs (0: not known). */
    data class NeedsMeteredOk(val estimateBytes: Long, override val rows: LibraryRows?, val savedAtMs: Long = 0) : LibraryState

    /**
     * The bucket cannot be used for [why] (the v1 reasons: a different backup, a newer format, the key, endpoint or clock, no such bucket, could not
     * reach it, connections off). [rows] is the saved list only when it is still this backup's (could not reach the bucket); never for a refused repository.
     */
    data class Refused(val why: CloudWhy, override val rows: LibraryRows? = null, val savedAtMs: Long = 0) : LibraryState
}

/** Info's "On this phone: yes, in DCIM/Camera / in Trash / not found / not checked". */
sealed interface PhonePlace {
    /** On the phone, in [folder] (a relative path such as `DCIM/Camera/`). */
    data class Here(val folder: String) : PhonePlace

    /** Only in the phone's Trash. */
    data object InTrash : PhonePlace

    /** Looked for and not found. */
    data object NotFound : PhonePlace

    /** Not looked for (only the cheap checks ran, and they did not find it). */
    data object NotChecked : PhonePlace
}

/** How far a visit has set the list beside the bucket's own objects (one listing of `o/`, a page of 1,000 names a request). */
enum class ObjectsCheck {
    /** Not looked at: a saved list, or a visit that has not come to it yet. */
    NOT_CHECKED,

    /** Being looked at now ("Checking your library"); the rows are what the list names so far. */
    CHECKING,

    /** Every object was listed and compared with the list. */
    CHECKED,

    /** The look could not be finished (the network, mobile data not allowed, a listing that does not end): files may be in the bucket and not here. */
    PARTIAL,
}

/** What the list could not say. Counts only. */
data class LibraryHealth(
    /** Index segments that do not open or have no valid first line. */
    val unreadable: Int = 0,
    /** Segment numbers no segment carries. */
    val gaps: Int = 0,
    /** Damaged lines of segments that open. */
    val badLines: Int = 0,
    /** Items the last backup check found missing in the bucket (marked, not selectable). */
    val lost: Int = 0,
    /** The bucket's key object is missing: the list was read with this phone's key, and the next backup writes the key object again. */
    val keyObjectMissing: Boolean = false,
    /** Whether the bucket's own objects were compared with the list in this visit. */
    val objects: ObjectsCheck = ObjectsCheck.NOT_CHECKED,
    /** Files in the bucket that no part of the list names, shown here from their own records (the next backup writes them into the list). */
    val unlisted: Int = 0,
    /**
     * Files in the bucket that no part of the list names and that are **not** shown: their records could not be read in this visit. Also the objects of
     * ids the list says were deleted, while a part of the list could not be read (that part may hold the entry that put the file back).
     */
    val hidden: Int = 0,
    /** Whether another look could show some of [hidden] (a read failed, or records were kept for the next). False: only the backup's own check adds them. */
    val moreToRead: Boolean = false,
    /** Deletions in the list that could not be read (they are among [badLines]): an item deleted from the backup may still be shown. */
    val damagedDeletes: Int = 0,
) {
    /** A part of the list cannot be read (a segment, a number no segment carries, a line). What it named may still be shown: [complete] says. */
    val damaged: Boolean get() = unreadable != 0 || gaps != 0 || badLines != 0

    /**
     * **Everything the bucket holds is in the rows**: its objects were listed in this visit and each one is named, by the list or by its own record.
     * A damaged part of the list does not take this away once that is so (what it named is shown from the objects themselves); a look that was
     * not made, or not finished, or that left files out, always does.
     */
    val complete: Boolean get() = objects == ObjectsCheck.CHECKED && hidden == 0
}

/**
 * The list as compact columns, sorted by date taken, newest first (date 0 last). One row per file: copies with the same folder, name and bytes are
 * folded under the newest ([olderCount]); two files that share a name and differ in content are two rows. No name and no folder here: [CloudLibrary.details].
 */
interface LibraryRows {
    val size: Int

    /** Every entry the list holds, older copies included, and their bytes: the footer's "N items, X GB in the bucket". */
    val entryCount: Int
    val entryBytes: Long

    fun id(i: Int): String
    fun takenMs(i: Int): Long
    fun sizeBytes(i: Int): Long
    fun mime(i: Int): String
    fun isVideo(i: Int): Boolean
    fun width(i: Int): Int
    fun height(i: Int): Int

    /** Blurred tile: the entry's `p`, or its folder is a private folder now. */
    fun isPrivate(i: Int): Boolean

    /** The bucket holds a thumbnail (`th`); false: the placeholder, and no request is made. */
    fun hasThumb(i: Int): Boolean

    /** Known to be on this phone (the cheap checks only). */
    fun onPhone(i: Int): Boolean

    /** The last backup check found the object missing. */
    fun lost(i: Int): Boolean

    /** Other copies of the same file with the same bytes in the bucket ("+N older"). */
    fun olderCount(i: Int): Int

    /** The row of [id], or -1. */
    fun indexOf(id: String): Int

    companion object {
        val EMPTY: LibraryRows = ListRows(emptyList())
    }
}

/** One row, for fakes, tests and the debug demo library. */
data class LibraryRow(
    val id: String,
    val takenMs: Long,
    val sizeBytes: Long,
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val isPrivate: Boolean = false,
    val hasThumb: Boolean = true,
    val onPhone: Boolean = false,
    val lost: Boolean = false,
    val olderCount: Int = 0,
) {
    val isVideo: Boolean get() = mime.startsWith("video/")
}

/** [LibraryRows] over a plain list, in the order given (fakes; the engine packs its own). */
class ListRows(private val rows: List<LibraryRow>, entryCount: Int? = null, entryBytes: Long? = null) : LibraryRows {
    private val byId: Map<String, Int> = rows.withIndex().associate { it.value.id to it.index }
    override val size: Int get() = rows.size
    override val entryCount: Int = entryCount ?: (rows.size + rows.sumOf { it.olderCount })
    override val entryBytes: Long = entryBytes ?: rows.sumOf { it.sizeBytes }
    override fun id(i: Int) = rows[i].id
    override fun takenMs(i: Int) = rows[i].takenMs
    override fun sizeBytes(i: Int) = rows[i].sizeBytes
    override fun mime(i: Int) = rows[i].mime
    override fun isVideo(i: Int) = rows[i].isVideo
    override fun width(i: Int) = rows[i].width
    override fun height(i: Int) = rows[i].height
    override fun isPrivate(i: Int) = rows[i].isPrivate
    override fun hasThumb(i: Int) = rows[i].hasThumb
    override fun onPhone(i: Int) = rows[i].onPhone
    override fun lost(i: Int) = rows[i].lost
    override fun olderCount(i: Int) = rows[i].olderCount
    override fun indexOf(id: String): Int = byId[id] ?: -1
}

/**
 * Why a thumbnail, a photo or a part of a video could not be had. The screens word each one; [REFUSED] carries the [CloudWhy] beside it.
 */
enum class OpenWhy {
    /** A tag did not pass, the object is not the length the list says, or it is not ours: "does not pass its check". Nothing of it is shown. */
    DAMAGED,

    /** The object is not in the bucket (404): "not in the bucket any more". */
    MISSING,

    /** Not enough free space on the phone to open it here (the result's needBytes says how much more). */
    NO_ROOM,

    /** No network now. */
    OFFLINE,

    /** On mobile data, and mobile data was not allowed for this one. */
    NEEDS_METERED,

    /** The bucket did not answer after the client's tries (a dropped connection, 5xx): Try again. */
    UNREACHABLE,

    /** The bucket answered a ranged read with something else (a 200 with the whole object, another range, too few bytes): "This bucket's answers cannot be used to open files". Never read. */
    BAD_ANSWERS,

    /** The bucket or the consent refuses (the [CloudWhy] beside it: the key, consent off, a different backup, ...). */
    REFUSED,

    /** The screen was left or Stop was pressed: nothing more is fetched. */
    CLOSED,
}

/** A thumbnail, decrypted into memory only. */
interface ThumbSource {
    /** Call only for a row whose [LibraryRows.hasThumb] is true. A private row is the caller's to blur: the sharp picture must never reach a cache. */
    suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult

    /**
     * The content address of the same file on this phone (docs/CLOUD_BACKUP.md section 13.9), checked now: null when it is not on this phone (then
     * [jpeg]). Asks nothing of the bucket. A tile made from it is the phone's own thumbnail, blurred for a private row as any other. The default (a
     * fake, the demo): never on the phone.
     */
    suspend fun onPhone(id: String): String? = null
}

sealed interface ThumbResult {
    /** The JPEG bytes, opened in memory (never written to disk in this form). */
    class Jpeg(val bytes: ByteArray) : ThumbResult

    /** The bucket has none for it (404): the placeholder, for the rest of this visit. */
    data object None : ThumbResult

    /** It does not pass its check, or is too big to be one: the placeholder with the "!" mark. Not saved. */
    data object Damaged : ThumbResult

    /** Not now, for [why] (offline, mobile data not allowed, the bucket unreachable or refused, the screen left). */
    data class Unavailable(val why: OpenWhy, val refused: CloudWhy? = null) : ThumbResult
}

/** Originals, opened by decrypting only the chunks needed. */
interface OriginalOpener {
    /**
     * The whole photo [id], decrypted and checked chunk by chunk; [progress] gets (bytes done, bytes in all), called on a background thread. Shown only
     * when every chunk opened: a photo is never partial. Up to 32 MB in memory; bigger ones (a RAW, a panorama) in the app's cache, removed when the
     * result is closed.
     */
    suspend fun photo(id: String, allowMetered: Boolean, progress: (done: Long, total: Long) -> Unit): OpenResult

    /** A video to play through a [ChunkSource]; nothing is fetched until the player opens it. Close the handle when the viewer moves on. */
    fun video(id: String, allowMetered: Boolean): VideoHandle

    /**
     * The content address of the same file on this phone, checked now (docs/CLOUD_BACKUP.md section 13.9): the viewer shows or plays the phone's own
     * file, and nothing is asked of the bucket; null when it is not on this phone (then [photo] or [video]). A private page stays covered whatever the
     * source. The default (a fake, the demo): never on the phone.
     */
    suspend fun onPhone(id: String): String? = null
}

sealed interface OpenResult {
    class InMemory(val bytes: ByteArray) : OpenResult

    /** A photo too big for memory, in the app's own cache; [close] removes it (and app start and Stop using sweep what a killed process left). */
    class InCache(val file: File, private val release: () -> Unit) : OpenResult, AutoCloseable {
        override fun close() = release()
    }

    /** [needBytes]: for [OpenWhy.NO_ROOM], how much more free space this needs (0 otherwise). */
    data class Failed(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0) : OpenResult
}

/** One opened video: what the player reads ([source], under its own `cloudvid://` address [uri]) and the end of it ([close]). */
interface VideoHandle : AutoCloseable {
    /**
     * `cloudvid://<session>`: the scheme of the cloud video source, never fetched by anything else, and unique per handle. It carries **no object id**
     * (the player may put its source's address in its own error lines); the source is [source], not something looked up by the address.
     */
    val uri: String

    val source: ChunkSource

    /**
     * Ends the video: its own connection is closed and its decrypted chunks are deleted. Safe on the main thread: it never waits for the network, and
     * the files are deleted on a thread of their own just after.
     */
    override fun close()
}

/**
 * What the video source (a Media3 `BaseDataSource` in ui/cloudlib) reads: decrypted bytes of one original at any position. Blocking: called on
 * the player's loading thread, never the main one. The player opens and closes its source many times (every seek); none of that ends this, only
 * [VideoHandle.close] does. Failures are [ChunkSourceException]; a wait for a fetch ends with [java.io.InterruptedIOException] when the waiting
 * thread is interrupted (the player cancels a load on a seek). **One reading thread at a time**: a read far from the window in flight abandons it, so a
 * second reader of the same source would cut the first one's fetch short.
 */
interface ChunkSource {
    /** The file's authenticated length (read from the object's own block, once; later calls answer at once). */
    @Throws(IOException::class)
    fun open(): Long

    /**
     * Up to [length] bytes at [position] into [buffer] at [offset]: the number read (at least 1 when [length] is above 0), or -1 at the end of the file.
     * A chunk that is not here yet is fetched (with the ones after it), and a fetch far from the one asked for now is abandoned.
     */
    @Throws(IOException::class)
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/** Why a [ChunkSource] could not serve: the same reasons a photo has ([OpenWhy]). A damaged chunk ends playback there; what played stays played. */
class ChunkSourceException(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0) : IOException("the cloud video cannot be read: $why")

/** The one restore queue of the phone (a foreground job the user starts, which parks when Android stops it). */
interface RestoreQueue {
    val state: StateFlow<RestoreState>

    /** What the restore sheet shows for [ids] (the newest copies the user chose): counts, sizes, free space and the refusals that keep Restore off. */
    suspend fun check(ids: List<String>): RestoreCheck

    /** Queues [ids] and starts the job (the app is on screen). False when it is refused now (see [check]). */
    fun start(ids: List<String>, allowMetered: Boolean): Boolean

    /** The user's Stop: what is done stays done, the rest waits for Continue or Clear. */
    fun stop()

    /** Continue after a pause or a stop (a tap, with the app on screen). */
    fun continueNow()

    /** Try again: queues the failed items only. */
    fun retryFailed()

    /** Forgets the queue (a stopped or finished one). */
    fun clear()

    /**
     * [clear], answering how it went: **false when the restore did not stop** (nothing was forgotten: say "The restore did not stop. Try again.");
     * true otherwise (forgotten, or a restore tapped meanwhile owns the queue and the card shows it). Off the main thread by itself. The default
     * (a fake, the demo) forgets and says true.
     */
    suspend fun clearNow(): Boolean {
        clear()
        return true
    }

    /**
     * Null when a restore may start on the phone's network now: an unmetered one, or any network when [allowMetered] (the restore's mobile-data
     * switch; for Continue and Try again, [RestoreState.allowMetered]); else why not. Nothing waits in the background for a network (owner decision
     * 3): [start] refuses then, and Continue and Try again leave the queue paused for the network instead of queueing work. Read when asked, no
     * callback. The default (a fake, the demo) has no rule.
     */
    fun networkNow(allowMetered: Boolean): RestoreNetwork? = null
}

/** Why a restore cannot start on the network the phone has now ([RestoreQueue.networkNow]). */
enum class RestoreNetwork {
    /** No network at all. */
    OFFLINE,

    /** Mobile data only, and it was not allowed for this restore: an unmetered network (usually Wi-Fi), or the switch. */
    NEEDS_UNMETERED,
}

enum class RestoreStatus {
    /** No restore queued: no card. */
    IDLE,
    GOING,

    /** The network went away, or the bucket could not be reached: Continue when it is back. */
    PAUSED_NETWORK,

    /** Android stopped it (the daily time limit, the app closed, a start it refused): Continue. */
    PAUSED_SYSTEM,

    /** A backup got in first (the two never run together, owner decision 8): Continue once it ends. Nothing was read. */
    PAUSED_BACKUP,

    /**
     * The phone cannot tell now what is on it (photo access became partial, photo location access was turned off, or MediaStore did not
     * answer): nothing is skipped or restored on a guess. Continue once access is back.
     */
    CANNOT_TELL,

    /** The phone needs [RestoreState.needBytes] more free space for the next file: Continue. */
    NO_ROOM,

    /** The user pressed Stop: Continue or Clear. */
    STOPPED,

    /** The bucket or the consent refuses ([RestoreState.refused]): the queue stops with those words. */
    REFUSED,

    /** The bucket's answers to ranged reads cannot be used ([OpenWhy.BAD_ANSWERS]): the queue stops with those words. */
    BAD_ANSWERS,

    /** Every item was looked at; [RestoreState.failed] says what could not be restored. */
    DONE,
}

/** Why one item could not be restored. */
enum class RestoreWhy {
    /** A chunk or the file's hash did not pass its check: the row was deleted. */
    DAMAGED,

    /** Not in the bucket any more. */
    MISSING,

    /** Deleted from the backup on purpose, on this or another device: not restored and never tried again. An item still held is put back first. */
    DELETED_FROM_BACKUP,

    /**
     * The phone did not let the file be written (or published), or showed it with another size than its own: such a file stays where it is,
     * never deleted, and gets no ledger row (the next backup takes it as a new file).
     */
    NOT_WRITTEN,
}

/** Counts only, never a name. */
data class RestoreState(
    val status: RestoreStatus = RestoreStatus.IDLE,
    val total: Int = 0,
    val restored: Int = 0,
    /** Already on this phone, checked by content (left out). */
    val alreadyHere: Int = 0,
    /** Found in the phone's Trash (left out: restoring from Trash is the better way back). */
    val inTrash: Int = 0,
    val failed: Map<RestoreWhy, Int> = emptyMap(),
    /** The failed items ("Show them", the "Not restored" chip). */
    val failedIds: List<String> = emptyList(),
    val bytesTotal: Long = 0,
    val bytesDone: Long = 0,
    /** For [RestoreStatus.NO_ROOM]: free space the next file still needs. */
    val needBytes: Long = 0,
    /** For [RestoreStatus.REFUSED]. */
    val refused: CloudWhy? = null,
    /** Mobile data was allowed for this restore (Continue is on on any network then). */
    val allowMetered: Boolean = false,
    /**
     * Of [restored]: the phone did not let the file's own date be set, so one with no date inside it (a PNG, a photo without a time zone) shows
     * the day of the restore. Restored all the same (the card can say it). Last, so no positional caller of the fields before it moves.
     */
    val datesNotKept: Int = 0,
) {
    val failedCount: Int get() = failed.values.sum()

    /** Items not looked at yet. */
    val left: Int get() = (total - restored - alreadyHere - inTrash - failedCount).coerceAtLeast(0)
}

/** Why the restore sheet keeps Restore off, most urgent first. */
enum class RestoreRefusal {
    /** Only some photos may be read: what is on the phone cannot be told. */
    PARTIAL_ACCESS,

    /** Photo locations may not be read: photos cannot be compared as the camera saved them. */
    NO_LOCATION_ACCESS,

    /** Not enough free space ([RestoreCheck.bytes] needed, [RestoreCheck.freeBytes] free). */
    NO_ROOM,

    /** A backup is going or queued (the sheet offers Stop). */
    BACKUP_RUNNING,

    /** A restore is queued already: its card is the place to go on. */
    RESTORE_RUNNING,
}

/** The restore sheet's facts for the items chosen. */
data class RestoreCheck(
    val photos: Int,
    val videos: Int,
    /** What the items weigh (what the restore needs on the phone and fetches). */
    val bytes: Long,
    val freeBytes: Long,
    /** Already known to be on this phone (the cheap checks); more may be found by content while it runs. */
    val alreadyHere: Int = 0,
    val refusals: List<RestoreRefusal> = emptyList(),
) {
    val count: Int get() = photos + videos
    val allowed: Boolean get() = refusals.isEmpty() && count > 0
}
