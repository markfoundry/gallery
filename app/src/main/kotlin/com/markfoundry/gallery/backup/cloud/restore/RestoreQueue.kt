package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.backup.cloud.CloudWhy
import com.markfoundry.gallery.backup.cloud.library.RestoreState
import com.markfoundry.gallery.backup.cloud.library.RestoreStatus
import com.markfoundry.gallery.backup.cloud.library.RestoreWhy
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

/** One item of the queue: an object id and its size, never a name. [why] for [Step.FAILED]. */
data class QueuedItem(val id: String, val size: Long, val step: Step = Step.WAITING, val uri: String? = null, val done: Long = 0, val why: RestoreWhy? = null)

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

/**
 * The durable restore queue, `no_backup/cloud-restore.json` (design 2 and 4): object ids, each item's step, its pending row's Uri and the
 * bytes written; **no name, folder or key**. Bound to the destination by [stamp] (a queue of another bucket, folder or key is not this one's).
 * Every save is whole: written beside the file, synced, then renamed over it, so a kill leaves the old queue or the new one, never half of
 * one. A file that cannot be read whole is no queue (its pending rows are hidden, and Android removes them after about a week).
 */
class RestoreQueueFile(
    private val file: File,
    private val stamp: String,
    /** Writes [bytes] into a file and makes them durable (a test's own breaks part way, as a kill would). */
    private val writer: (File, ByteArray) -> Unit = ::writeSynced,
) {
    @Synchronized
    fun load(): QueueData? {
        if (!file.isFile) return null
        return try {
            parse(JSONObject(file.readText()))
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Saves [data] whole (beside, synced, renamed). Throws [IOException] when it could not: the step it was to record has not happened. */
    @Synchronized
    fun save(data: QueueData) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        writer(tmp, toJson(data).toString().toByteArray(Charsets.UTF_8))
        if (!tmp.renameTo(file)) throw IOException("could not save the restore queue")
    }

    /**
     * A new queue of [items] (object id and size, the user's order; an id named twice is queued once), going. Null when a queue that has not
     * ended is here already: its card is where to go on (Continue or Clear).
     */
    @Synchronized
    fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean): QueueData? {
        val now = load()
        if (now != null && now.status != RestoreStatus.DONE) return null
        val seen = HashSet<String>()
        val data = QueueData(RestoreStatus.GOING, items.filter { seen.add(it.first) }.map { QueuedItem(it.first, it.second) }, allowMetered, orphans = now?.orphans.orEmpty())
        save(data)
        return data
    }

    /** The user's Stop: what is done stays done. A queue that ended stays as it is. */
    @Synchronized
    fun stop(): QueueData? = change { if (it.status == RestoreStatus.DONE) it else it.copy(status = RestoreStatus.STOPPED) }

    /** Continue after a pause, a stop, no room or a refusal: going again (the job is started by the caller). */
    @Synchronized
    fun continueNow(): QueueData? = change { if (it.status == RestoreStatus.DONE) it else it.copy(status = RestoreStatus.GOING, refused = null, needBytes = 0) }

    /** Try again: the failed items only are queued again; a pending row a failure left goes with the next run. */
    @Synchronized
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

    /** Forgets the queue (call [RestoreEngine.clear], which removes its hidden rows first). */
    @Synchronized
    fun delete() {
        File(file.parentFile, file.name + ".tmp").delete()
        if (file.exists() && !file.delete()) throw IOException("could not remove the restore queue")
    }

    private inline fun change(block: (QueueData) -> QueueData): QueueData? {
        val now = load() ?: return null
        val next = block(now)
        if (next != now) save(next)
        return next
    }

    private fun toJson(d: QueueData): JSONObject = JSONObject()
        .put("v", VERSION)
        .put("stamp", stamp)
        .put("status", d.status.name)
        .put("metered", d.allowMetered)
        .put("need", d.needBytes)
        .also { o -> d.refused?.let { o.put("refused", it.name) } }
        .put("orphans", JSONArray(d.orphans))
        .put(
            "items",
            JSONArray(
                d.items.map { i ->
                    JSONObject().put("id", i.id).put("s", i.size).put("step", i.step.name).put("done", i.done)
                        .also { o -> i.uri?.let { o.put("uri", it) } }
                        .also { o -> i.why?.let { o.put("why", it.name) } }
                },
            ),
        )

    /** The queue in [o], or null when it is not this destination's, of another version, or not whole. */
    private fun parse(o: JSONObject): QueueData? {
        if (o.optInt("v") != VERSION || o.optString("stamp") != stamp) return null
        val list = o.getJSONArray("items")
        val items = (0 until list.length()).map { n ->
            val i = list.getJSONObject(n)
            val id = i.getString("id")
            require(isId(id)) { "not an id" }
            val size = i.getLong("s")
            val done = i.getLong("done")
            require(size >= 0 && done in 0..size) { "not a size" }
            QueuedItem(id, size, Step.valueOf(i.getString("step")), i.optString("uri").ifEmpty { null }, done, if (i.has("why")) RestoreWhy.valueOf(i.getString("why")) else null)
        }
        val orphans = o.optJSONArray("orphans")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return QueueData(
            RestoreStatus.valueOf(o.getString("status")),
            items,
            o.optBoolean("metered"),
            if (o.has("refused")) CloudWhy.valueOf(o.getString("refused")) else null,
            o.optLong("need"),
            orphans,
        )
    }

    companion object {
        const val VERSION = 1
        const val FILE_NAME = "cloud-restore.json"

        private fun isId(text: String) = text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' }

        /** The default writer: the bytes, then an fsync, before the rename makes them the queue. */
        fun writeSynced(file: File, bytes: ByteArray) {
            FileOutputStream(file).use {
                it.write(bytes)
                it.fd.sync()
            }
        }
    }
}
