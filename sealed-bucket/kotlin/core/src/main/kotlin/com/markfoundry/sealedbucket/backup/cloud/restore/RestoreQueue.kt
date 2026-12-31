package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Where one item of a restore is (design 3.5). Each is saved before the step after it begins. */
enum class Step {
    /** Not looked at yet (or queued again by Try again). */
    WAITING,

    /** A hidden pending row exists ([QueuedItem.uri], saved before a byte is written); [QueuedItem.done] bytes of it are written and synced. */
    WRITING,

    /** Published (every chunk and the hash passed first); the ledger row is next. */
    PUBLISHED,

    /** Ends. */
    RESTORED,
    HERE,
    IN_TRASH,
    FAILED,
    ;

    val ended: Boolean get() = this >= RESTORED
}

/**
 * One item of the queue: an object id and its size, never a name. [why] for [Step.FAILED]. [dateLost]: the phone did not let the file's own date
 * be set before its publish (it was published all the same). [shown]: for [Step.PUBLISHED], the row as its publish read it back, so a resume
 * writes the ledger row only for the file exactly as it was shown (never for one edited since).
 */
data class QueuedItem(
    val id: String,
    val size: Long,
    val step: Step = Step.WAITING,
    val uri: String? = null,
    val done: Long = 0,
    val why: RestoreWhy? = null,
    val dateLost: Boolean = false,
    val shown: Shown? = null,
)

/** A published row as its publish read it back: its media id, size and DATE_MODIFIED (milliseconds). No name. */
data class Shown(val mediaId: Long, val sizeBytes: Long, val modifiedMs: Long) {
    /** [row] is still the file that was shown: the same row, size and modified time (any write to it moves the time). */
    fun same(row: PublishedRow): Boolean = row.mediaId == mediaId && row.sizeBytes == sizeBytes && row.modifiedMs == modifiedMs

    companion object {
        fun of(row: PublishedRow) = Shown(row.mediaId, row.sizeBytes, row.modifiedMs)
    }
}

/** The whole queue as saved. [orphans]: Uris of hidden pending rows a failure could not delete, deleted at the next run or clear. */
data class QueueData(
    val status: RestoreStatus,
    val items: List<QueuedItem>,
    val allowMetered: Boolean = false,
    val refused: CloudWhy? = null,
    val needBytes: Long = 0,
    val orphans: List<String> = emptyList(),
) {
    /** What the screens show: counts and bytes only. The bytes of an item in [Step.WRITING] count as far as they are written. */
    fun state(): RestoreState {
        val failed = items.filter { it.step == Step.FAILED }
        return RestoreState(
            status = status,
            total = items.size,
            restored = items.count { it.step == Step.RESTORED },
            datesNotKept = items.count { it.step == Step.RESTORED && it.dateLost },
            alreadyHere = items.count { it.step == Step.HERE },
            inTrash = items.count { it.step == Step.IN_TRASH },
            failed = failed.groupingBy { it.why ?: RestoreWhy.NOT_WRITTEN }.eachCount(),
            failedIds = failed.map { it.id },
            bytesTotal = items.sumOf { it.size },
            bytesDone = items.sumOf { if (it.step.ended || it.step == Step.PUBLISHED) it.size else if (it.step == Step.WRITING) it.done else 0 },
            needBytes = if (status == RestoreStatus.NO_ROOM) needBytes else 0,
            refused = if (status == RestoreStatus.REFUSED) refused else null,
            allowMetered = allowMetered,
        )
    }
}

/** The queue file is gone (Clear, Stop using removed it): a save does not make it again. */
internal class QueueGone : IOException("the restore queue was removed")

/**
 * The durable restore queue, `no_backup/cloud-restore.json` (design 2 and 4): object ids, each item's step, its pending row's Uri and the
 * bytes written; **no name, folder or key**. Bound to the destination by [stamp] (a queue of another bucket, folder or key is not this one's).
 * A whole save is written beside the file, synced, then renamed over it, so a kill leaves the old queue or the new one, never half of
 * one. A file that cannot be read whole is no queue (its pending rows are hidden, and Android removes them after about a week).
 *
 * A save that changes one item of a going queue is **one synced line** added to `cloud-restore.json.log` instead ([RestoreQueueLog]), so a
 * restore of thousands of items does not write the whole list at every step. The queue is the file plus the lines of its own generation; the
 * log is folded back into the file on any other change, on the first save of each queue object (so of each run) and once it is
 * as large as the file.
 *
 * A [stamp] of null is the view of what holds no key (the card's Stop, Continue and counts, Stop using): it reads the queue whatever its stamp and
 * keeps the file's own stamp on a save. It may change the status or remove the queue; it never begins one, and only a stamped queue is run.
 */
class RestoreQueueFile(
    private val file: File,
    private val stamp: String?,
    /** Writes [bytes] into a file and makes them durable (a test's own breaks part way, as a kill would). */
    private val writer: (File, ByteArray) -> Unit = ::writeSynced,
    /** Adds [bytes] to the end of a file and makes them durable: one step in the log (a test's own breaks part way, as a kill would). */
    private val appender: (File, ByteArray) -> Unit = ::appendSynced,
) {
    /** Shared by every queue object of this file: the worker's and the screen's never interleave a look and a save. */
    private val lock: Shared = sharedOf(file)
    private val log = File(file.parentFile, file.name + RestoreQueueLog.SUFFIX)

    /** What this object saved last, for as long as no other save or removal came between ([Shared.saves]). */
    private var saved: Saved? = null

    fun load(): QueueData? = synchronized(lock) {
        if (!file.isFile) return null
        return try {
            val o = JSONObject(file.readText())
            parse(o)?.let { whole -> RestoreQueueLog.replay(whole, o.optString("gen"), log) }
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Saves [data]: one line in the log when it differs by one item from what this object saved last, else whole (beside, synced, renamed).
     * Throws [IOException] when it could not: the engine does nothing more, as after a kill at this step. A queue that is gone (Clear, Stop using)
     * is not made again: [QueueGone] (only [begin] makes a queue).
     */
    fun save(data: QueueData): Unit = synchronized(lock) {
        if (!file.isFile) throw QueueGone()
        val was = saved
        val index = was?.let { stepIn(it, data) }
        if (was == null || index == null || !step(was, index, data)) write(data)
    }

    private fun write(data: QueueData) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        val stamped = stamp ?: rawOf(file)?.optString("stamp")?.takeIf { it.isNotEmpty() } ?: throw IOException("no restore queue to change")
        // Only a going queue takes steps: its file names a generation, and only a log of that generation is ever read with it.
        val gen = if (data.status == RestoreStatus.GOING) RestoreQueueLog.newGeneration() else null
        saved = null
        lock.saves++
        writer(tmp, toJson(data, stamped, gen).toString().toByteArray(Charsets.UTF_8))
        if (!tmp.renameTo(file)) throw IOException("could not save the restore queue")
        // The file holds every step now. A log that will not go is of an older generation: never read, and no step is added to it.
        log.delete()
        if (gen != null && !log.exists()) saved = Saved(data, gen, 0, 0, file.length(), file.lastModified(), lock.saves)
    }

    /** The one item that [next] changes in what [was] saved, when nothing else differs and the files are as this object left them; else null. */
    private fun stepIn(was: Saved, next: QueueData): Int? {
        if (lock.saves != was.saves) return null
        if (next.status != RestoreStatus.GOING || next.items.size != was.data.items.size || was.data.copy(items = next.items) != next) return null
        if (file.length() != was.fileBytes || file.lastModified() != was.fileTime || log.length() != was.logBytes) return null
        var index = -1
        for (i in next.items.indices) {
            val a = was.data.items[i]
            val b = next.items[i]
            if (a === b || a == b) continue
            if (index >= 0 || a.id != b.id || a.size != b.size) return null
            index = i
        }
        return index.takeIf { it >= 0 }
    }

    /** Adds the step to the log. False when the log has grown as large as the file (or [MIN_LOG]): the caller saves whole, which empties it. */
    private fun step(was: Saved, index: Int, next: QueueData): Boolean {
        val bytes = RestoreQueueLog.line(was.gen, was.seq + 1, index, itemJson(next.items[index]), first = was.logBytes == 0L)
        if (was.logBytes + bytes.size > maxOf(was.fileBytes, MIN_LOG)) return false
        // Nothing is known of the log until the line is through: a save after a failed one is whole.
        saved = null
        lock.saves++
        appender(log, bytes)
        saved = Saved(next, was.gen, was.seq + 1, was.logBytes + bytes.size, was.fileBytes, was.fileTime, lock.saves)
        return true
    }

    /**
     * A new queue of [items] (object id and size, the user's order; an id named twice is queued once), going. Null when a queue that has not
     * ended is here already: its card is where to go on (Continue or Clear).
     */
    fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean): QueueData? = synchronized(lock) {
        checkNotNull(stamp) { "a queue is begun only for a destination" }
        val now = load()
        if (now != null && now.status != RestoreStatus.DONE) return null
        val seen = HashSet<String>()
        val data = QueueData(RestoreStatus.GOING, items.filter { seen.add(it.first) }.map { QueuedItem(it.first, it.second) }, allowMetered, orphans = now?.orphans.orEmpty())
        write(data)
        return data
    }

    /** The user's Stop: what is done stays done. A queue that ended stays as it is. */
    fun stop(): QueueData? = change { if (it.status == RestoreStatus.DONE) it else it.copy(status = RestoreStatus.STOPPED) }

    /** Continue after a pause, a stop, no room or a refusal: going again (the job is started by the caller). */
    fun continueNow(): QueueData? = change { if (it.status == RestoreStatus.DONE) it else it.copy(status = RestoreStatus.GOING, refused = null, needBytes = 0) }

    /** Try again: the failed items only are queued again; a pending row a failure left goes with the next run. */
    fun retryFailed(): QueueData? = change { q ->
        if (q.items.none { it.step == Step.FAILED }) {
            q
        } else {
            val left = q.items.filter { it.step == Step.FAILED }.mapNotNull { it.uri }
            q.copy(
                status = RestoreStatus.GOING,
                items = q.items.map { if (it.step == Step.FAILED) QueuedItem(it.id, it.size) else it },
                refused = null,
                needBytes = 0,
                orphans = q.orphans + left,
            )
        }
    }

    /**
     * A run that did not go on (Android's own rerun of the work, a foreground it refused, a destination that cannot be read): a queue still going
     * waits for Continue with [status] ([refused] for [RestoreStatus.REFUSED]). Any other queue stays as it is.
     */
    fun pause(status: RestoreStatus, refused: CloudWhy? = null): QueueData? = change {
        if (it.status == RestoreStatus.GOING) it.copy(status = status, refused = refused.takeIf { status == RestoreStatus.REFUSED }) else it
    }

    /**
     * These ids were deleted from the backup on purpose: an item of one that is not on the phone yet (waiting, part written, or failed for another reason)
     * ends as [RestoreWhy.DELETED_FROM_BACKUP], and a hidden row of it goes with the next run or clear. One that was published or found here stays as it
     * is: its file is the user's. Call with no run going.
     */
    fun endDeleted(ids: Set<String>): QueueData? = change { q ->
        val hit = q.items.filter { it.id in ids && (it.step < Step.PUBLISHED || it.step == Step.FAILED) && it.why != RestoreWhy.DELETED_FROM_BACKUP }
        if (hit.isEmpty()) {
            q
        } else {
            q.copy(
                items = q.items.map { if (it in hit) QueuedItem(it.id, it.size, Step.FAILED, why = RestoreWhy.DELETED_FROM_BACKUP) else it },
                orphans = q.orphans + hit.mapNotNull { it.uri },
            )
        }
    }

    /** Forgets the queue (a host calls it through `RestoreJob.clear` or `Repository.forgetLocal`, which remove its hidden rows first). */
    fun delete(): Unit = synchronized(lock) {
        saved = null
        lock.saves++
        File(file.parentFile, file.name + ".tmp").delete()
        if (file.exists() && !file.delete()) throw IOException("could not remove the restore queue")
        // After the file: a log with no file is nothing, a file without its log would be an older queue.
        log.delete()
    }

    /** One look and one save under the file's lock (every queue object of this file takes the same one). */
    private inline fun change(block: (QueueData) -> QueueData): QueueData? = synchronized(lock) {
        val now = load() ?: return null
        val next = block(now)
        if (next != now) save(next)
        return next
    }

    /** Every hidden row's Uri the queue names (its items' and its orphans'): for Clear and Stop using, which delete them (the phone deletes only a hidden row of this app). */
    fun uris(): List<String> = load()?.let { q -> (q.items.mapNotNull { it.uri } + q.orphans).distinct() }.orEmpty()

    private fun toJson(d: QueueData, stamped: String, gen: String?): JSONObject = JSONObject()
        // A file that steps may follow is one an older build must not read without them: it has its own version.
        .put("v", if (gen == null) VERSION else STEPPED)
        .also { o -> gen?.let { o.put("gen", it) } }
        .put("stamp", stamped)
        .put("status", d.status.name)
        .put("metered", d.allowMetered)
        .put("need", d.needBytes)
        // An unusable format layer is this process's alone, and an older build has no such name: it is never saved.
        .also { o -> d.refused?.takeIf { it != CloudWhy.FORMAT_UNAVAILABLE }?.let { o.put("refused", it.name) } }
        .put("orphans", JSONArray(d.orphans))
        .put("items", JSONArray(d.items.map(::itemJson)))

    /**
     * The queue in [o], or null when it is not this destination's, of another version, or not whole (a row it names by anything but a MediaStore
     * Uri, a step that needs a row and names none, a file that takes steps and names no generation).
     */
    private fun parse(o: JSONObject): QueueData? {
        val v = o.optInt("v")
        if ((v != VERSION && v != STEPPED) || (stamp != null && o.optString("stamp") != stamp)) return null
        require(v == VERSION || o.optString("gen").isNotEmpty()) { "no generation" }
        val list = o.getJSONArray("items")
        val items = (0 until list.length()).map { n -> itemOf(list.getJSONObject(n)) }
        val orphans = o.optJSONArray("orphans")?.let { a -> (0 until a.length()).map { a.getString(it).also { u -> require(isMediaUri(u)) { "not a row" } } } }.orEmpty()
        return QueueData(
            RestoreStatus.valueOf(o.getString("status")),
            items,
            o.optBoolean("metered"),
            if (o.has("refused")) CloudWhy.valueOf(o.getString("refused")) else null,
            o.optLong("need"),
            orphans,
        )
    }

    /** What one queue object saved last: the queue, where its file and its log stood, and the count of saves then. */
    private class Saved(val data: QueueData, val gen: String, val seq: Int, val logBytes: Long, val fileBytes: Long, val fileTime: Long, val saves: Long)

    /** One per queue file in the process: the lock of every look and save, and a count of the saves and removals by any queue object. */
    private class Shared {
        var saves = 0L
    }

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "cloud-restore.json"

        /** The version of a going queue's file, which steps in the log may follow: an older build reads it as no queue, never as an old one. */
        private const val STEPPED = 2

        /** A log smaller than this is not folded into a small file: a short queue does not write itself whole at every step. */
        private const val MIN_LOG = 64L * 1024

        private fun isId(text: String) = text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' }

        private fun itemJson(i: QueuedItem): JSONObject = JSONObject().put("id", i.id).put("s", i.size).put("step", i.step.name).put("done", i.done)
            .also { o -> i.uri?.let { o.put("uri", it) } }
            .also { o -> i.why?.let { o.put("why", it.name) } }
            .also { o -> if (i.dateLost) o.put("dl", true) }
            .also { o -> i.shown?.let { o.put("shown", JSONArray().put(it.mediaId).put(it.sizeBytes).put(it.modifiedMs)) } }

        /** The item in [i]; throws when it is not whole (the file and the log read their items alike). */
        internal fun itemOf(i: JSONObject): QueuedItem {
            val id = i.getString("id")
            require(isId(id)) { "not an id" }
            val size = i.getLong("s")
            val done = i.getLong("done")
            require(size >= 0 && done in 0..size) { "not a size" }
            val shown = i.optJSONArray("shown")?.let { Shown(it.getLong(0), it.getLong(1), it.getLong(2)) }
            val step = Step.valueOf(i.getString("step"))
            val uri = i.optString("uri").ifEmpty { null }
            // A row being written or shown is named by its Uri; only MediaStore's own are ever saved.
            require(uri?.let(::isMediaUri) ?: (step != Step.WRITING && step != Step.PUBLISHED)) { "not a row" }
            return QueuedItem(
                id, size, step, uri, done,
                if (i.has("why")) RestoreWhy.valueOf(i.getString("why")) else null, i.optBoolean("dl"), shown,
            )
        }

        /** A MediaStore row's Uri, as the phone port makes them: a queue that names anything else is not one of ours. */
        internal fun isMediaUri(text: String) = text.startsWith(MEDIA_URI) && text.length > MEDIA_URI.length && text.none { it.isWhitespace() }

        private const val MEDIA_URI = "content://media/"

        private fun rawOf(file: File): JSONObject? = try {
            if (file.isFile) JSONObject(file.readText()).takeIf { it.optInt("v") == VERSION || it.optInt("v") == STEPPED } else null
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        }

        private val shared = java.util.concurrent.ConcurrentHashMap<String, Shared>()

        private fun sharedOf(file: File): Shared = shared.getOrPut(file.absolutePath) { Shared() }

        /** The default writer: the bytes, then an fsync, before the rename makes them the queue. */
        fun writeSynced(file: File, bytes: ByteArray) {
            FileOutputStream(file).use {
                it.write(bytes)
                it.fd.sync()
            }
        }

        /** The default appender: the bytes at the end of the file, then an fsync. */
        fun appendSynced(file: File, bytes: ByteArray) {
            FileOutputStream(file, true).use {
                it.write(bytes)
                it.fd.sync()
            }
        }
    }
}
