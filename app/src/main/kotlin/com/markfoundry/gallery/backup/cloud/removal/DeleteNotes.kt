package com.markfoundry.gallery.backup.cloud.removal

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What was noted of one item when it was deleted. */
data class DeleteLook(val takenMs: Long, val isPrivate: Boolean, val folderPrint: String? = null)

/**
 * What this phone remembers of its own deletes besides the package's sealed queue: the size and kind of each item it asked to delete (the cloud's
 * list keeps no size for a deleted item, and the screens say how much is freed), the last run's counts for the card, why the last run did not
 * finish, and when the cloud was last looked at for items to erase. Object ids, sizes, counts, and of each item when it was taken and whether it was private: never a name or a folder (of the folder only a mark that tells a private one again). Bound to
 * [stamp], the mark of this key and this place, so nothing of it follows a change of destination. Nothing in it can cause a delete.
 */
class DeleteNotes(private val file: File, private val stamp: String) {
    private val sizes = LinkedHashMap<String, Pair<Long, Boolean>>()
    private val looks = LinkedHashMap<String, DeleteLook>()
    private var result: DeleteResult? = null
    private var wait = DeleteWait.NETWORK
    private var refused: CloudWhy? = null
    private var lookedAtMs = 0L
    private val erased = LinkedHashSet<String>()
    private val kept = LinkedHashMap<String, Pair<Long, Long>>()
    private var cannotErase = false
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file.takeIf { it.isFile } ?: return
        try {
            val o = JSONObject(f.readText())
            if (o.optString("stamp") != stamp) return
            o.optJSONObject("sizes")?.let { s -> for (id in s.keys()) s.getJSONArray(id).let { sizes[id] = it.getLong(0) to (it.getInt(1) == 1) } }
            o.optJSONObject("looks")?.let { l -> for (id in l.keys()) l.getJSONArray(id).let { looks[id] = DeleteLook(it.getLong(0), it.getInt(1) == 1, it.optString(2).ifEmpty { null }) } }
            result = o.optJSONObject("result")?.let(::resultOf)
            wait = DeleteWait.entries.firstOrNull { it.name == o.optString("wait") } ?: DeleteWait.NETWORK
            refused = CloudWhy.entries.firstOrNull { it.name == o.optString("refused") }
            lookedAtMs = o.optLong("looked")
            o.optJSONArray("erased")?.let { a -> for (i in 0 until a.length()) erased += a.getString(i) }
            o.optJSONObject("kept")?.let { k -> for (id in k.keys()) k.getJSONArray(id).let { kept[id] = it.getLong(0) to it.getLong(1) } }
            cannotErase = o.optBoolean("cannotErase")
        } catch (_: JSONException) {
            // A damaged file is no notes: the sizes are then not known, and the words leave them out.
            sizes.clear()
            looks.clear()
            erased.clear()
            kept.clear()
            result = null
        } catch (_: IOException) {
            sizes.clear()
            looks.clear()
        }
    }

    private fun resultOf(o: JSONObject) = DeleteResult(
        held = o.optInt("held"), heldBytes = bytes(o, "heldBytes"), holdDays = o.optInt("holdDays", CloudDeleteRules.HOLD_DAYS), erasing = o.optInt("erasing"),
        erased = o.optInt("erased"), erasedBytes = bytes(o, "erasedBytes"), putBack = o.optInt("putBack"), putBackElsewhere = o.optInt("putBackElsewhere"),
        erasedElsewhere = o.optInt("erasedElsewhere"), erasedBefore = o.optInt("erasedBefore"), tooLate = o.optInt("tooLate"),
        cannotErase = o.optBoolean("cannotErase"), erasePaused = o.optBoolean("erasePaused"),
    )

    private fun bytes(o: JSONObject, key: String): Long? = if (o.has(key)) o.getLong(key) else null

    private fun json(r: DeleteResult) = JSONObject()
        .put("held", r.held).put("holdDays", r.holdDays).put("erasing", r.erasing).put("erased", r.erased).put("putBack", r.putBack)
        .put("putBackElsewhere", r.putBackElsewhere).put("erasedElsewhere", r.erasedElsewhere).put("erasedBefore", r.erasedBefore).put("tooLate", r.tooLate)
        .put("cannotErase", r.cannotErase).put("erasePaused", r.erasePaused)
        .also { o -> r.heldBytes?.let { o.put("heldBytes", it) } }
        .also { o -> r.erasedBytes?.let { o.put("erasedBytes", it) } }

    private fun save() {
        val o = JSONObject().put("stamp", stamp).put("wait", wait.name).put("refused", refused?.name ?: "").put("looked", lookedAtMs)
        o.put("sizes", JSONObject().also { s -> for ((id, v) in sizes) s.put(id, JSONArray().put(v.first).put(if (v.second) 1 else 0)) })
        o.put("looks", JSONObject().also { l -> for ((id, v) in looks) l.put(id, JSONArray().put(v.takenMs).put(if (v.isPrivate) 1 else 0).put(v.folderPrint ?: "")) })
        result?.let { o.put("result", json(it)) }
        o.put("erased", JSONArray(erased.toList())).put("cannotErase", cannotErase)
        o.put("kept", JSONObject().also { k -> for ((id, t) in kept) k.put(id, JSONArray().put(t.first).put(t.second)) })
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(tmp).use {
                it.write(o.toString().toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (_: IOException) {
            // Not saved: the words then lack a size after a restart. Nothing that is deleted or kept depends on this file.
        }
    }

    /** The items a delete was asked for, as the sheet showed them. */
    @Synchronized
    fun remember(items: Collection<DeleteItem>) {
        load()
        for (i in items) {
            sizes[i.id] = i.sizeBytes to i.isVideo
            i.isPrivate?.let { looks[i.id] = DeleteLook(i.takenMs, it, i.folderPrint) }
        }
        save()
    }

    /** The size and whether it is a video, or null for an id this phone did not delete itself. */
    @Synchronized
    fun sizeOf(id: String): Pair<Long, Boolean>? {
        load()
        return sizes[id]
    }

    @Synchronized
    fun sizes(): Map<String, Pair<Long, Boolean>> {
        load()
        return HashMap(sizes)
    }

    /** When each was taken and whether it was private, for the ids this phone deleted itself. */
    @Synchronized
    fun looks(): Map<String, DeleteLook> {
        load()
        return HashMap(looks)
    }

    /** Ids that are live again or erased with no file here: nothing shows them any more. */
    @Synchronized
    fun forget(ids: Collection<String>) {
        load()
        val gone = ids.toSet()
        val sized = sizes.keys.removeAll(gone)
        if (looks.keys.removeAll(gone) || sized) save()
    }

    @Synchronized
    fun result(): DeleteResult? {
        load()
        return result
    }

    @Synchronized
    fun wait(): Pair<DeleteWait, CloudWhy?> {
        load()
        return wait to refused
    }

    @Synchronized
    fun lookedAtMs(): Long {
        load()
        return lookedAtMs
    }

    /** A run ended: why it did not finish (or [DeleteWait.NETWORK] when it did), and what it did when it did anything. */
    @Synchronized
    fun ran(wait: DeleteWait, refused: CloudWhy?, result: DeleteResult?, lookedAtMs: Long?) {
        load()
        this.wait = wait
        this.refused = refused.takeIf { wait == DeleteWait.CANNOT }
        if (result != null && !result.nothing) this.result = result
        if (lookedAtMs != null) this.lookedAtMs = lookedAtMs
        save()
    }

    /**
     * What a run's look for items to erase found, as its result said it: the ids whose objects are gone, the ids it left alone (each with the two
     * times of the line it was kept under), and whether the key in use cannot erase. Only what the list of deleted items shows depends on it.
     */
    @Synchronized
    fun purged(gone: Collection<String>, keptUnder: Map<String, Pair<Long, Long>>, cannotErase: Boolean) {
        load()
        erased += gone
        kept.keys.removeAll(gone.toSet())
        kept.putAll(keptUnder)
        this.cannotErase = cannotErase
        save()
    }

    @Synchronized
    fun erased(): Set<String> {
        load()
        return erased.toSet()
    }

    /** The ids a run left alone, each with the times of the line it was kept under: void once the list shows another line for the id. */
    @Synchronized
    fun kept(): Map<String, Pair<Long, Long>> {
        load()
        return HashMap(kept)
    }

    @Synchronized
    fun cannotErase(): Boolean {
        load()
        return cannotErase
    }

    @Synchronized
    fun dismissResult() {
        load()
        if (result != null) {
            result = null
            save()
        }
    }

    companion object {
        const val FILE_NAME = "cloud-delete-notes.json"
    }
}
