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
 * writes, **recorded before it is written**, so a request applied again after a kill knows its own line.
 */
@SealedBucketInternal
class RemovalItem(val id: String, val seen: Tombstone?, var wrote: Tombstone? = null, var step: RemovalStep = RemovalStep.QUEUED)

@SealedBucketInternal
class RemovalRow(val rowId: Long, val action: RemovalAction, val holdDays: Int, val askedAtMs: Long, val items: MutableList<RemovalItem>)

/**
 * The requests to delete from the backup that are not applied yet (`cloud-removals.json` in `Host.keep`; spec/CLOUD_DELETE.md section 5.1): the first of the two
 * durable facts a removal is driven by (the index is the other). Sealed with the journal key and bound to [stamp], the mark of this key and this place:
 * **a queue of another destination or key does not open and is forgotten**, so a request can never be applied to a bucket it was not made for. A file that
 * does not open or parse is forgotten the same way: a lost request deletes nothing.
 */
@SealedBucketInternal
class RemovalQueue(private val file: File?, private val keys: CloudKeys, stamp: String) {
    private val ad = "gcb1/removals/$stamp".toByteArray()
    private val rows = ArrayList<RemovalRow>()
    private var next = 1L
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file?.takeIf { it.isFile } ?: return
        val key = keys.journal()
        try {
            val o = JSONObject(String(Gcm.open(key, f.readBytes(), ad), Charsets.UTF_8))
            next = o.optLong("next", 1).coerceAtLeast(1)
            val list = o.optJSONArray("rows") ?: JSONArray()
            for (i in 0 until list.length()) rowOf(list.getJSONObject(i))?.let(rows::add)
        } catch (_: GeneralSecurityException) {
            // Another key's or another place's, or changed: not this destination's requests.
            rows.clear()
        } catch (_: JSONException) {
            rows.clear()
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
            items += RemovalItem(id, tombstoneOf(id, it.optJSONArray("seen")), tombstoneOf(id, it.optJSONArray("wrote")), step)
        }
        if (items.isEmpty()) return null
        return RemovalRow(o.getLong("id"), action, o.optInt("hold").coerceAtLeast(0), o.optLong("at"), items)
    }

    private fun json(t: Tombstone) = JSONArray().put(t.atMs).put(t.purgeAfterMs)

    /** The queue as it is now, put in place whole (written beside, made durable, renamed over): a kill leaves the old one or the new one. */
    @Synchronized
    fun save() {
        load()
        val f = file ?: return
        if (rows.isEmpty()) {
            if (f.exists() && !f.delete()) throw IOException("could not clear the removal queue")
            return
        }
        val o = JSONObject().put("v", 1).put("next", next).put(
            "rows",
            JSONArray(
                rows.map { r ->
                    JSONObject().put("id", r.rowId).put("a", r.action.name).put("hold", r.holdDays).put("at", r.askedAtMs).put(
                        "items",
                        JSONArray(
                            r.items.map { i ->
                                JSONObject().put("id", i.id).put("s", i.step.name).also { j ->
                                    i.seen?.let { j.put("seen", json(it)) }
                                    i.wrote?.let { j.put("wrote", json(it)) }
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

    @Synchronized
    fun rows(): List<RemovalRow> {
        load()
        return rows.toList()
    }

    /** Saves a new request, every id [RemovalStep.QUEUED]. Durable before it returns. */
    @Synchronized
    fun add(action: RemovalAction, holdDays: Int, items: List<RemovalItem>, nowMs: Long): RemovalRow {
        load()
        val row = RemovalRow(next++, action, holdDays, nowMs, items.toMutableList())
        rows += row
        try {
            save()
        } catch (e: IOException) {
            rows.remove(row)
            throw e
        }
        return row
    }

    /** Takes the ids of [rowId] that are still [RemovalStep.QUEUED] out of the queue; how many went. What is marked already is a put back's to undo. */
    @Synchronized
    fun cancel(rowId: Long): Int {
        load()
        val row = rows.firstOrNull { it.rowId == rowId } ?: return 0
        val before = row.items.size
        row.items.removeAll { it.step == RemovalStep.QUEUED && it.wrote == null }
        if (row.items.isEmpty()) rows.remove(row)
        save()
        return before - row.items.size
    }

    /** [item] of [row] is done with; a row with nothing left goes. Not saved: the caller saves once. */
    @Synchronized
    fun drop(row: RemovalRow, item: RemovalItem) {
        row.items.remove(item)
        if (row.items.isEmpty()) rows.remove(row)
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
