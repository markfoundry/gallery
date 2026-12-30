package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.actions.ShareLocation
import com.markfoundry.gallery.actions.ShareOut
import com.markfoundry.gallery.actions.SharePreparer
import com.markfoundry.gallery.actions.ShareText
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.OpenResult
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalOpener
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** The most one Send takes, and the free space it leaves on the phone. */
class SendLimit(val items: Int, val bytes: Long, val reserveBytes: Long)

/**
 * One Send (docs/CLOUD_SEND.md): up to 30 items and 500 MB (the decimal units of every size the app shows), and 200 MB stay free on the phone after
 * the copies are made. A send is made ready while the user waits with the sheet open, and its copies stay in the cache for a day: both are kept short.
 */
val CLOUD_SEND_LIMIT = SendLimit(items = 30, bytes = 500L * 1000 * 1000, reserveBytes = 200L * 1000 * 1000)

/** One item to send, as the list's rows say it: no name and no folder. */
data class SendItem(val id: String, val isVideo: Boolean, val sizeBytes: Long)

/**
 * What a Send was asked for and what it takes: the items the bucket has that are not covered. A private item is left out here exactly where Restore
 * is off for it in the viewer (a covered page), and in the grid, where its tile is blurred: it is sent from its own page once that is shown. An item
 * the last backup check found missing is left out as Restore leaves it out.
 */
class SendChoice(
    val items: List<SendItem>,
    val privateLeftOut: Int = 0,
    val lostLeftOut: Int = 0,
    /** Asked from the viewer's page of the item, where a covered page can be shown; false from the grid, where a tile cannot. */
    val onPage: Boolean = false,
) {
    val bytes: Long get() = items.sumOf { it.sizeBytes }

    companion object {
        /** The grid's selection ([ids]) over the list on screen. An id the list does not name is not sent. */
        fun ofRows(rows: LibraryRows?, ids: List<String>): SendChoice {
            val items = ArrayList<SendItem>(ids.size)
            var private = 0
            var lost = 0
            for (id in ids) {
                val i = rows?.indexOf(id) ?: -1
                when {
                    i < 0 || rows == null -> Unit
                    rows.lost(i) -> lost++
                    rows.isPrivate(i) -> private++
                    else -> items += SendItem(id, rows.isVideo(i), rows.sizeBytes(i))
                }
            }
            return SendChoice(items, private, lost)
        }

        /** The viewer's page of [id]: [covered] as the viewer covers it now ([CloudVeil.covers]); a private page that was shown is sent. */
        fun ofPage(id: String, facts: ViewerFacts?, covered: Boolean): SendChoice = when {
            facts == null || facts.lost -> SendChoice(emptyList(), lostLeftOut = 1, onPage = true)
            covered -> SendChoice(emptyList(), privateLeftOut = 1, onPage = true)
            else -> SendChoice(listOf(SendItem(id, facts.isVideo, facts.sizeBytes)))
        }
    }
}

/** What a Send needs of this phone (the cache, the network now, the phone's own files), or a fake in tests. */
interface SendPhone {
    /** The cache's `share` folder: the one folder the app's file provider exposes. Only whole copies are ever in it. */
    val shareDir: File

    /** Where a copy is written until it is whole: in the cache, outside what the file provider exposes ([CloudSendFiles.WORK_DIR]). */
    val workDir: File

    /** "Remove location when sharing" (Settings > Privacy). */
    val stripLocation: Boolean

    /** Free space of the cache's volume now. */
    fun freeBytes(): Long

    fun nowMs(): Long

    /** The file's own name and type, for the copy the other app gets; null when the list does not name it. */
    suspend fun nameOf(id: String): SendName?

    /** Copies the phone's own file at [uri] (the same file as the bucket's, [OriginalOpener.onPhone]) into [to]; false when it cannot be read. */
    fun copyPhone(uri: String, to: File): Boolean

    /** The platform's own reading of a copy: no location in it. */
    fun platformSaysNoLocation(file: File, isVideo: Boolean): Boolean = true
}

class SendName(val name: String, val mime: String)

/** One copy ready for another app. */
class SentFile(val file: File, val mime: String, val isVideo: Boolean)

/** What the Send sheet shows now. */
sealed interface SendStep {
    data object Checking : SendStep

    /**
     * The reader needs a request and the phone is on mobile data, which this send was not allowed: asked with the most that would be fetched ([bytes]:
     * every item that is not this phone's own; what Saved copies keeps of them is not fetched). No request was made on mobile data.
     */
    data class AskMobileData(val bytes: Long) : SendStep

    /** Item [index] (from 1) of [count] is being fetched or copied; [doneBytes] of [totalBytes] over the whole send. */
    data class Getting(val index: Int, val count: Int, val doneBytes: Long, val totalBytes: Long, val isVideo: Boolean) : SendStep

    /** Every copy is whole and in the share folder: the screen opens Android's share sheet. [note]: what happened to locations, or null. */
    class Ready(val files: List<SentFile>, val folder: File, val note: String?) : SendStep

    /** Nothing is sent, for the reason in [text]: nothing is left in the cache and nothing waits. */
    data class Said(val text: String) : SendStep

    /** The user cancelled: the sheet closes. */
    data object Cancelled : SendStep
}

/** The mobile data question, raised where the reader refused: [bytes] as [SendStep.AskMobileData]. */
private class NeedsMobileData(val bytes: Long) : Exception()

/** Why a Send stopped: a reason of the bucket's readers, with what goes beside it. */
class SendFailure(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0) : Exception()

/**
 * "Send" from the Cloud library (docs/CLOUD_SEND.md): the originals of [choice] are read through the visit's own read-only reader ([originals], the
 * one the viewer shows a page with), written decrypted into the cache, and handed to Android's share sheet once every one is whole. It asks nothing
 * of the backup's engine and takes no lock of it: a backup or a restore goes on beside it.
 *
 * - The same file on this phone is copied from the phone, and what Saved copies keeps is read from there by the reader: neither is fetched again.
 * - Unmetered by default: the reader refuses a request on mobile data before it is made, and the question is asked then (never for what the
 *   phone or Saved copies already holds). Offline says so and stops: nothing is queued.
 * - The app leaving the screen ([left]) stops it and deletes its copies, unless they were handed to the share sheet already ([handOver]).
 * - All or nothing: a failure or Cancel deletes every copy made so far. A copy is written under [SendPhone.workDir] and moves into the share folder
 *   only when the whole send is ready, so a process that ends mid-way leaves nothing another app can be given ([CloudSendFiles.sweepLeft] at the next start).
 */
class CloudSendModel(
    private val originals: OriginalOpener,
    private val phone: SendPhone,
    private val choice: SendChoice,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val limit: SendLimit = CLOUD_SEND_LIMIT,
) {
    private val _step = MutableStateFlow<SendStep>(SendStep.Checking)
    val step: StateFlow<SendStep> = _step.asStateFlow()
    private var job: Job? = null

    /** The folder the copies are being written into now, so Cancel can delete it without waiting for a read in flight to end. */
    @Volatile private var working: File? = null

    /** The phone's own file of an item ([OriginalOpener.onPhone] asks nothing of the bucket); one that could not be read is taken out. */
    private val onPhone = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Cancel or [left]: nothing a run says or makes after it counts. */
    @Volatile private var stopped = false

    /** The copies were given to the share sheet ([handOver]): they are the other app's to read now, and leaving the app no longer deletes them. */
    @Volatile private var handed = false

    fun start() = launch(allowMetered = false)

    /** "Send anyway" after the mobile data question. */
    fun sendOnMobileData() {
        if (_step.value is SendStep.AskMobileData) launch(allowMetered = true)
    }

    /** Cancel: the fetch stops and what was written goes. Also the sheet closing by any way. */
    fun cancel() = stop { now -> if (now is SendStep.Said) now else SendStep.Cancelled }

    /**
     * The app left the screen (the activity stopped). Unless the copies were handed over already, the send ends as Cancel ends it, whatever it was
     * doing: a copy from the phone and a read that already ended do not go through the visit's reader, so its closing does not stop them, and a page
     * shown when Send was tapped is covered again by the time the app is back. The sheet then says why, not a share sheet nobody asked the lock for.
     */
    fun left() {
        if (handed) return
        stop { now -> if (now is SendStep.Said || now === SendStep.Cancelled) now else SendStep.Said(CloudSendText.LEFT) }
    }

    /**
     * The screen is about to open the share sheet over a send that is ready: the copies, or null when there is nothing to hand over now (the app
     * left meanwhile, or Cancel). Call on the main thread right before `startActivity`; from then on [left] keeps the copies.
     */
    fun handOver(): SendStep.Ready? {
        // After a stop the step is never Ready, so this one check is the whole rule.
        val ready = _step.value as? SendStep.Ready ?: return null
        handed = true
        return ready
    }

    private fun stop(end: (SendStep) -> SendStep) {
        stopped = true
        val running = job
        job = null
        running?.cancel()
        // The step this stop replaced, in one step: a Ready that a run sets at the same moment is either seen here (and deleted) or refused by [say].
        val now = _step.getAndUpdate(end)
        // Whole copies that were not handed over go before this returns (30 small folders at most): nothing can be offered from them after.
        (now as? SendStep.Ready)?.let { CloudSendFiles.delete(it.folder) }
        // What is being written goes at once, off the caller's thread: a photo's request in flight ends by itself (one window at most), and its
        // bytes are then written nowhere.
        working?.let { w -> Thread({ CloudSendFiles.delete(w) }, "cloud-send-cancel").apply { isDaemon = true }.start() }
    }

    /** What a run says: never over a stop (a progress line or an end that comes in after it changes nothing). */
    private fun say(step: SendStep) = _step.update { if (stopped) it else step }

    /** The share sheet could not be opened: the copies go now, and the sheet says so. */
    fun notTaken() {
        (_step.value as? SendStep.Ready)?.let { CloudSendFiles.delete(it.folder) }
        handed = false
        _step.value = SendStep.Said(CloudSendText.NO_SHEET)
    }

    private fun launch(allowMetered: Boolean) {
        if (stopped) return
        job?.cancel()
        // At once, on the caller's thread: a second tap finds no question to answer.
        say(SendStep.Checking)
        job = scope.launch {
            val end = try {
                run(allowMetered)
            } catch (e: CancellationException) {
                throw e
            } catch (e: NeedsMobileData) {
                SendStep.AskMobileData(e.bytes)
            } catch (e: SendFailure) {
                SendStep.Said(CloudSendText.failed(e.why, e.refused, e.needBytes, choice))
            }
            say(end)
            // Stopped as the last copy became whole: the copies are not offered, so they go.
            if (end is SendStep.Ready && _step.value !== end) withContext(NonCancellable + io) { CloudSendFiles.delete(end.folder) }
        }
    }

    private suspend fun run(allowMetered: Boolean): SendStep {
        val items = choice.items
        if (items.isEmpty()) return SendStep.Said(CloudSendText.nothing(choice))
        // No request: asked of the phone only. (Past the limit nothing is sent, so no more are asked than can tell one item from many.)
        if (!allowMetered) for (item in items.take(limit.items + 1)) originals.onPhone(item.id)?.let { onPhone[item.id] = it }
        if (items.size > limit.items || choice.bytes > limit.bytes) {
            return SendStep.Said(CloudSendText.overLimit(choice, limit, onPhone = items.size == 1 && onPhone.containsKey(items[0].id)))
        }
        val need = choice.bytes + limit.reserveBytes - withContext(io) { phone.freeBytes() }
        if (need > 0) return SendStep.Said(CloudSendText.noRoom(need, items.size))
        return make(items, allowMetered)
    }

    private suspend fun make(items: List<SendItem>, allowMetered: Boolean): SendStep {
        val work = CloudSendFiles.newFolder(phone.workDir, phone.nowMs())
        // Where the whole copies go: known before the move, so a stop that lands during or just after it still finds them.
        val shared = File(phone.shareDir, work.name)
        var kept = false
        working = work
        try {
            withContext(io) {
                SharePreparer.cleanOld(phone.shareDir, phone.nowMs())
                if (!work.mkdirs()) throw SendFailure(OpenWhy.NO_ROOM)
            }
            val made = ArrayList<SentFile>(items.size)
            val went = ArrayList<Pair<ShareLocation, Boolean>>(items.size)
            var before = 0L
            val total = choice.bytes
            for ((n, item) in items.withIndex()) {
                coroutineContext.ensureActive()
                val progress = { done: Long -> say(SendStep.Getting(n + 1, items.size, before + done.coerceIn(0, item.sizeBytes), total, item.isVideo)) }
                progress(0)
                val named = phone.nameOf(item.id)
                val mime = named?.mime?.takeIf { it.isNotBlank() } ?: if (item.isVideo) "video/*" else "image/*"
                // A folder of its own for each, so every copy keeps its file's name.
                val file = withContext(io) {
                    val own = File(work, n.toString())
                    if (!own.mkdirs()) throw SendFailure(OpenWhy.NO_ROOM)
                    File(own, SharePreparer.safeName(named?.name ?: CloudSendFiles.fallbackName(n, item.isVideo)))
                }
                try {
                    fetch(item, file, allowMetered, progress)
                } catch (e: SendFailure) {
                    // The reader refuses a request on mobile data before it is made. "Send anyway" starts the send again from its first item (an
                    // earlier one may have been fetched on Wi-Fi a moment ago), so the question counts every item that is not this phone's own:
                    // the most that can be fetched. What Saved copies keeps of them is not, hence "Up to".
                    if (e.why != OpenWhy.NEEDS_METERED) throw e
                    throw NeedsMobileData(items.filter { !onPhone.containsKey(it.id) }.sumOf { it.sizeBytes })
                }
                if (phone.stripLocation) went += withContext(io) { SharePreparer.stripCopy(file) { phone.platformSaysNoLocation(it, item.isVideo) } } to item.isVideo
                made += SentFile(file, mime, item.isVideo)
                before += item.sizeBytes
            }
            coroutineContext.ensureActive()
            // Whole: the folder moves into what the file provider exposes in one step (the same volume), and the copies are found under it.
            val moved = withContext(io) { phone.shareDir.mkdirs(); work.renameTo(shared) }
            if (!moved) throw SendFailure(OpenWhy.NO_ROOM)
            kept = true
            return SendStep.Ready(made.map { SentFile(File(shared, it.file.relativeTo(work).path), it.mime, it.isVideo) }, shared, ShareText.noteOf(went))
        } finally {
            // A failure, Cancel or the screen left: nothing of this send stays.
            working = null
            if (!kept) {
                withContext(NonCancellable + io) {
                    CloudSendFiles.delete(work)
                    CloudSendFiles.delete(shared)
                }
            }
        }
    }

    /** The original of [item] into [to]: from this phone when the same file is on it, else through the bucket's reader. */
    private suspend fun fetch(item: SendItem, to: File, allowMetered: Boolean, progress: (Long) -> Unit) {
        val uri = onPhone[item.id]
        if (uri != null && withContext(io) { runCatching { phone.copyPhone(uri, to) }.getOrDefault(false) }) {
            progress(item.sizeBytes)
            return
        }
        // The phone's copy could not be read: the bucket's, under the same network rule, and counted as the bucket's from here on.
        if (uri != null) {
            onPhone.remove(item.id)
            withContext(io) { to.delete() }
        }
        if (item.isVideo) video(item, to, allowMetered, progress) else photo(item, to, allowMetered, progress)
    }

    private suspend fun photo(item: SendItem, to: File, allowMetered: Boolean, progress: (Long) -> Unit) {
        when (val result = originals.photo(item.id, allowMetered) { done, _ -> progress(done) }) {
            is OpenResult.Failed -> throw SendFailure(result.why, result.refused, result.needBytes)
            is OpenResult.InMemory -> withContext(io) { disk { to.writeBytes(result.bytes) } }
            is OpenResult.InCache -> result.use { r -> withContext(io) { disk { r.file.copyTo(to, overwrite = true) } } }
        }
    }

    /** A video is read whole, in order, through the source the player reads: every chunk is checked as it comes. */
    private suspend fun video(item: SendItem, to: File, allowMetered: Boolean, progress: (Long) -> Unit) {
        val handle = originals.video(item.id, allowMetered)
        try {
            // The reads block: Cancel interrupts the thread, and closing the handle ends a fetch in flight.
            runInterruptible(io) {
                val size = handle.source.open()
                val buffer = ByteArray(BUFFER)
                disk { to.outputStream() }.use { out ->
                    var at = 0L
                    while (at < size) {
                        val n = handle.source.read(at, buffer, 0, minOf(BUFFER.toLong(), size - at).toInt())
                        if (n < 0) break
                        disk { out.write(buffer, 0, n) }
                        at += n
                        progress(at)
                    }
                    // Shorter than its own authenticated length: not the file.
                    if (at != size) throw SendFailure(OpenWhy.DAMAGED)
                }
            }
        } catch (e: ChunkSourceException) {
            coroutineContext.ensureActive()
            throw SendFailure(e.why, e.refused, e.needBytes)
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw SendFailure(OpenWhy.UNREACHABLE)
        } finally {
            handle.close()
        }
    }

    /** [block], a write to the cache: a failure there is no room, never "could not reach the bucket". */
    private inline fun <T> disk(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw SendFailure(OpenWhy.NO_ROOM)
    }

    private companion object {
        const val BUFFER = 256 * 1024
    }
}

/** The files of a Send in the cache. */
object CloudSendFiles {
    /** `cache/cloud-send`: copies not whole yet. The file provider does not expose it. */
    const val WORK_DIR = "cloud-send"
    const val SHARE_DIR = "share"
    private val RUNS = AtomicLong()

    /** A folder of one send: "cloud-" first, so it is never taken for a photo's own share copy (those start with the photo's id). */
    fun newFolder(root: File, nowMs: Long): File = File(root, "cloud-$nowMs-${RUNS.incrementAndGet()}")

    fun fallbackName(n: Int, isVideo: Boolean): String = if (isVideo) "video-${n + 1}" else "photo-${n + 1}"

    fun delete(folder: File) {
        folder.deleteRecursively()
    }

    /**
     * App start: what a process that ended mid-send left under [workDir] goes (decrypted, never whole, never offered to another app), and the share
     * copies over a day old with it. Not while a send runs: only at start, before any can.
     */
    fun sweepLeft(workDir: File, shareDir: File, nowMs: Long) {
        workDir.deleteRecursively()
        cleanShared(shareDir, nowMs)
    }

    /** The share folder's day rule ([SharePreparer.cleanOld]), also asked when the app comes to the front: a big send does not wait for the next share to go. */
    fun cleanShared(shareDir: File, nowMs: Long) = SharePreparer.cleanOld(shareDir, nowMs)

    /** The type of the send: the one item's own, or the kind every item shares. */
    fun mimeOf(files: List<SentFile>): String =
        files.singleOrNull()?.mime ?: ShareOut.mimeOf(files.map { it.isVideo })
}
