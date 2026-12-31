package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What a request asks for its ids. */
@SealedBucketInternal
enum class RemovalAction { DELETE, ERASE_NOW, PUT_BACK }

/**
 * How far one id of a request has got (spec/CLOUD_DELETE.md section 5.1). [QUEUED]: saved, nothing of it is in the bucket for sure; a cancel takes it out.
 * [MARKED]: its line is in a stored segment; the ledger and the saved copies are still to be settled. An id that is settled leaves the queue.
 */
@SealedBucketInternal
enum class RemovalStep { QUEUED, MARKED }

/**
 * One id of a request. [seen]: the winning tombstone the user saw (Erase now, put back): nothing is written over another. [wrote]: the tombstone this request
 * writes, **recorded before it is written**, so a request applied again after a kill knows its own line. [claimed]: a run has begun to put the id back (its
 * thumbnail may be written already). An id with [wrote] or [claimed] is no longer a cancel's to take out. [holds]: a put back that was asked for while the
 * item could still be put back: until it is written or cancelled this phone's purge leaves the id alone, and it is written however late it reaches the
 * bucket, when its objects are still there.
 */
@SealedBucketInternal
class RemovalItem(
    val id: String,
    val seen: Tombstone?,
    var wrote: Tombstone? = null,
    var step: RemovalStep = RemovalStep.QUEUED,
    var claimed: Boolean = false,
    val holds: Boolean = false,
)

@SealedBucketInternal
class RemovalRow(val rowId: Long, val action: RemovalAction, val holdDays: Int, val askedAtMs: Long, val items: MutableList<RemovalItem>)

/**
 * The requests to delete from the backup that are not applied yet (`cloud-removals.json` in `Host.keep`; spec/CLOUD_DELETE.md section 5.1): the first of the two
 * durable facts a removal is driven by (the index is the other). Sealed with the journal key and bound to [stamp], the mark of this key and this place:
 * **a queue of another destination or key does not open**, so a request can never be applied to a bucket it was not made for. A file that does not open or
 * parse holds no request: a lost request deletes nothing.
 *
 * **The file is the queue, and nothing of it is kept in memory between two calls**: a screen and a run hold two of these over one file, so every change is
 * made in one step under a lock of that file (read, changed, put back whole), and a run changes an id only by naming it ([claim], [settle]). What a
 * screen cancelled is then never written back by a run, and what a screen asked for during a run is not lost by it.
 */
@SealedBucketInternal
class RemovalQueue(private val file: File, private val keys: CloudKeys, stamp: String) {
    private val ad = "gcb1/removals/$stamp".toByteArray()

    /** One lock for one file in this process, whoever opened it. */
    private val lock: Any = locks.computeIfAbsent(file.absoluteFile.path) { Any() }

    private class Data(val rows: MutableList<RemovalRow> = ArrayList(), var next: Long = 1, var changed: Boolean = false)

    private fun read(): Data {
        if (!file.isFile) return Data()
        val key = keys.journal()
        try {
            val o = JSONObject(String(Gcm.open(key, file.readBytes(), ad), Charsets.UTF_8))
            val data = Data(next = o.optLong("next", 1).coerceAtLeast(1))
            val list = o.optJSONArray("rows") ?: JSONArray()
            for (i in 0 until list.length()) rowOf(list.getJSONObject(i))?.let(data.rows::add)
            return data
        } catch (_: GeneralSecurityException) {
            // Another key's, or changed: not this destination's requests.
            return Data()
        } catch (_: JSONException) {
            return Data()
        } finally {
            key.fill(0)
        }
    }

    private fun tombstoneOf(id: String, a: JSONArray?): Tombstone? = a?.takeIf { it.length() == 2 }?.let { Tombstone(id, it.getLong(0), it.getLong(1)) }

    private fun rowOf(o: JSONObject): RemovalRow? {
        val action = RemovalAction.entries.firstOrNull { it.name == o.optString("a") } ?: return null
        val items = ArrayList<RemovalItem>()
        val list = o.optJSONArray("items") ?: return null
        for (i in 0 until list.length()) {
            val it = list.getJSONObject(i)
            val id = it.optString("id")
            // An id that is not one is never carried on: nothing can be made of it but a name that is not an object's.
            if (!Purge.isId(id)) continue
            val step = RemovalStep.entries.firstOrNull { s -> s.name == it.optString("s") } ?: continue
            items += RemovalItem(id, tombstoneOf(id, it.optJSONArray("seen")), tombstoneOf(id, it.optJSONArray("wrote")), step, it.optBoolean("c"), it.optBoolean("h"))
        }
        if (items.isEmpty()) return null
        return RemovalRow(o.getLong("id"), action, o.optInt("hold").coerceAtLeast(0), o.optLong("at"), items)
    }

    private fun json(t: Tombstone) = JSONArray().put(t.atMs).put(t.purgeAfterMs)

    /** [data] put in place whole (written beside, made durable, renamed over): a kill leaves the old queue or the new one. */
    private fun write(data: Data) {
        val f = file
        if (data.rows.isEmpty()) {
            if (f.exists() && !f.delete()) throw IOException("could not clear the removal queue")
            return
        }
        val o = JSONObject().put("v", 1).put("next", data.next).put(
            "rows",
            JSONArray(
                data.rows.map { r ->
                    JSONObject().put("id", r.rowId).put("a", r.action.name).put("hold", r.holdDays).put("at", r.askedAtMs).put(
                        "items",
                        JSONArray(
                            r.items.map { i ->
                                JSONObject().put("id", i.id).put("s", i.step.name).also { j ->
                                    i.seen?.let { j.put("seen", json(it)) }
                                    i.wrote?.let { j.put("wrote", json(it)) }
                                    if (i.claimed) j.put("c", true)
                                    if (i.holds) j.put("h", true)
                                }
                            },
                        ),
                    )
                },
            ),
        )
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        val key = keys.journal()
        try {
            FileOutputStream(tmp).use {
                it.write(Gcm.seal(key, o.toString().toByteArray(Charsets.UTF_8), ad))
                it.fd.sync()
            }
        } finally {
            key.fill(0)
        }
        if (!tmp.renameTo(f)) throw IOException("could not save the removal queue")
    }

    /** One change of the queue: read from the file, changed by [block], and put back (when it changed) before anyone else reads it. */
    private fun <T> change(block: (Data) -> T): T = synchronized(lock) {
        val data = read()
        val out = block(data)
        if (data.changed) write(data)
        out
    }

    private fun Data.item(rowId: Long, id: String): RemovalItem? = rows.firstOrNull { it.rowId == rowId }?.items?.firstOrNull { it.id == id }

    /** The queue as the file holds it now: a copy, which no later change shows in. */
    fun rows(): List<RemovalRow> = synchronized(lock) { read().rows }

    /**
     * Saves a new request, every id [RemovalStep.QUEUED]. Durable before it returns. Its number is never one an earlier row had, also after the file was
     * cleared (an Undo kept on a screen can then only name its own request): later than every number given in this process, and not before [nowMs].
     *
     * **Null, and nothing saved, when one of the ids is in the queue already** ([asked]): two requests for one id in one run would both be judged
     * against the same reading of the list, and the second would be lost with the wrong words. The first is cancelled, or applied, before another is taken.
     */
    fun add(action: RemovalAction, holdDays: Int, items: List<RemovalItem>, nowMs: Long): RemovalRow? = change { data ->
        val waiting = data.rows.flatMapTo(HashSet()) { r -> r.items.map { it.id } }
        if (items.any { it.id in waiting }) return@change null
        val row = RemovalRow(maxOf(data.next, nowMs, lastRow.get() + 1), action, holdDays, nowMs, items.toMutableList())
        lastRow.set(row.rowId)
        data.next = row.rowId + 1
        data.rows += row
        data.changed = true
        row
    }

    /** Those of [ids] that a request in the queue names (queued, or marked and not settled yet). */
    fun asked(ids: Collection<String>): Set<String> {
        val waiting = rows().flatMapTo(HashSet()) { r -> r.items.map { it.id } }
        return ids.filterTo(LinkedHashSet()) { it in waiting }
    }

    /**
     * Takes the ids of [rowId] that nothing was begun for out of the queue; how many went. An id whose line a run recorded, or whose put back a run began,
     * stays and is not counted: that one is a put back's (or a new delete's) to undo.
     */
    fun cancel(rowId: Long): Int = change { data ->
        val row = data.rows.firstOrNull { it.rowId == rowId } ?: return@change 0
        val before = row.items.size
        row.items.removeAll { it.step == RemovalStep.QUEUED && it.wrote == null && !it.claimed }
        if (row.items.isEmpty()) data.rows.remove(row)
        data.changed = before != row.items.size
        before - row.items.size
    }

    /**
     * A run takes [id] of [rowId] for itself before anything of it is written: [wrote], the tombstone it is about to write (null: it begins a put back).
     * **False, and nothing recorded, when the id is no longer queued in that row** (a cancel took it out since the run read the queue): the run then
     * writes nothing for it.
     */
    fun claim(rowId: Long, id: String, wrote: Tombstone?): Boolean = change { data ->
        val item = data.item(rowId, id)?.takeIf { it.step == RemovalStep.QUEUED } ?: return@change false
        if (wrote != null) item.wrote = wrote else item.claimed = true
        data.changed = true
        true
    }

    /** A put back that was begun and wrote nothing (the bucket did not answer) is a cancel's to take out again. */
    fun release(rowId: Long, id: String) = change { data ->
        data.item(rowId, id)?.takeIf { it.claimed }?.let {
            it.claimed = false
            data.changed = true
        }
    }

    /**
     * What a run found out, in one step: the ids of [marked] (each a row's number and an id) have their line in a stored segment, the ids of [done] are
     * settled, or nothing is to be written for them, and leave the queue. A row with nothing left goes.
     */
    fun settle(marked: Collection<Pair<Long, String>> = emptyList(), done: Collection<Pair<Long, String>> = emptyList()) {
        if (marked.isEmpty() && done.isEmpty()) return
        change { data ->
            for ((rowId, id) in marked) data.item(rowId, id)?.let { it.step = RemovalStep.MARKED }
            for ((rowId, id) in done) data.rows.firstOrNull { it.rowId == rowId }?.items?.removeAll { it.id == id }
            data.rows.removeAll { it.items.isEmpty() }
            data.changed = true
        }
    }

    private companion object {
        val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

        /** The latest row number given in this process. */
        val lastRow = java.util.concurrent.atomic.AtomicLong()
    }
}

/**
 * What the purge and the put backs of this device keep between runs (`cloud-removed.json` in `Host.keep`; spec/CLOUD_DELETE.md sections 5.2 and 6.1), for this
 * key and place only ([stamp]). Nothing in it can cause an erase: a lost file means an id is asked about once more.
 * - [keptUnder]: ids the purge left alone because something of theirs was written as late as the tombstone's segment, each with that tombstone. The record
 *   is void once another tombstone wins.
 * - [erased]: ids whose objects are gone, so nothing is asked about them again.
 * - [cannotErase]: the access key id that was found unable to erase a version (cleared when the key changes).
 * - [putBacks]: ids put back whose two objects are looked at once more by the next run.
 */
@SealedBucketInternal
class RemovalState(private val file: File?, private val stamp: String? = null) {
    private val kept = LinkedHashMap<String, Tombstone>()
    private val erased = LinkedHashSet<String>()
    private val putBacks = LinkedHashSet<String>()
    private var cannotEraseKey: String? = null
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file?.takeIf { it.isFile } ?: return
        try {
            val o = JSONObject(f.readText())
            if (stamp != null && o.optString("stamp") != stamp) return
            o.optJSONArray("kept")?.let { a ->
                for (i in 0 until a.length()) a.getJSONArray(i).let { k -> k.getString(0).takeIf(Purge::isId)?.let { id -> kept[id] = Tombstone(id, k.getLong(1), k.getLong(2)) } }
            }
            o.optJSONArray("erased")?.let { a -> for (i in 0 until a.length()) a.getString(i).takeIf(Purge::isId)?.let(erased::add) }
            o.optJSONArray("putBacks")?.let { a -> for (i in 0 until a.length()) a.getString(i).takeIf(Purge::isId)?.let(putBacks::add) }
            cannotEraseKey = o.optString("cannotErase").takeIf { it.isNotEmpty() }
        } catch (_: JSONException) {
            kept.clear()
            erased.clear()
            putBacks.clear()
            cannotEraseKey = null
        }
    }

    /** What was read is given up: the next question reads the file again (a run reads the records as another writer's run left them). */
    @Synchronized
    fun reopen() {
        kept.clear()
        erased.clear()
        putBacks.clear()
        cannotEraseKey = null
        loaded = false
    }

    private fun save() {
        val f = file ?: return
        f.parentFile?.mkdirs()
        val o = JSONObject()
            .put("kept", JSONArray(kept.values.map { JSONArray().put(it.id).put(it.atMs).put(it.purgeAfterMs) }))
            .put("erased", JSONArray(erased.toList()))
            .put("putBacks", JSONArray(putBacks.toList()))
            .put("cannotErase", cannotEraseKey ?: "")
        if (stamp != null) o.put("stamp", stamp)
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(o.toString().toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        if (!tmp.renameTo(f)) throw IOException("could not save the removal state")
    }

    /** The tombstone the purge kept [id] under, or null. */
    @Synchronized
    fun keptUnder(id: String): Tombstone? {
        load()
        return kept[id]
    }

    @Synchronized
    fun erased(): Set<String> {
        load()
        return erased.toSet()
    }

    @Synchronized
    fun cannotErase(keyId: String): Boolean {
        load()
        return cannotEraseKey != null && cannotEraseKey == keyId
    }

    @Synchronized
    fun putBacks(): Set<String> {
        load()
        return putBacks.toSet()
    }

    @Synchronized
    fun putBack(id: String, again: Boolean) {
        load()
        if (if (again) putBacks.add(id) else putBacks.remove(id)) save()
    }

    /**
     * What a purge found. [stillDeleted]: the winning tombstone of every id the fresh view calls deleted: a kept record of an id that is live again, or
     * under another tombstone, is void, and an id that is live again is no longer "erased" (it was uploaded anew).
     */
    @Synchronized
    fun record(result: PurgeResult, stillDeleted: Map<String, Tombstone>, keyId: String) {
        load()
        kept.entries.removeAll { (id, t) -> stillDeleted[id] != t }
        erased.retainAll(stillDeleted.keys)
        kept.putAll(result.kept)
        erased.addAll(result.erased)
        kept.keys.removeAll(result.erased.toSet())
        cannotEraseKey = if (result.cannotErase) keyId else null
        save()
    }
}
