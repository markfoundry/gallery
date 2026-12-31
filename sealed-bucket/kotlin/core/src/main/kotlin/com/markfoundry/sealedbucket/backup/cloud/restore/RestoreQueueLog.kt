package com.markfoundry.sealedbucket.backup.cloud.restore

import java.io.File
import java.security.SecureRandom
import org.json.JSONException
import org.json.JSONObject

/**
 * The steps of a going restore queue, `cloud-restore.json.log`: a first line that names the log's version and the generation of the queue
 * file it follows, then one line a step (its number, the item's place and the item as it is now; ids, a hidden row's Uri and byte counts,
 * **no name, folder or key**). Each line is added whole and synced before the step after it begins.
 *
 * Read with the file, never guessed at: a last line a kill cut short (no line end) did not happen, nor did a **last** line that is no JSON
 * at all (a sector torn at power loss: the step after it never began, so the queue is the one before that save); a log of another
 * generation is one the file has taken in already and is not read; and **anything else that is not exactly a step of this queue** (a newer
 * log version, a line before the last that does not parse, a name this build does not know, a number out of turn, another item at that
 * place) makes the whole queue unreadable.
 */
internal object RestoreQueueLog {
    const val SUFFIX = ".log"
    private const val VERSION = 1
    private val HEAD = setOf("jv", "g")
    private val STEP = setOf("n", "i", "item")

    /** Line [n] as JSON. Null when it is the last line and is no JSON: that save did not happen. Any other such line throws. */
    private fun json(lines: List<String>, n: Int): JSONObject? = try {
        JSONObject(lines[n])
    } catch (e: JSONException) {
        if (n == lines.lastIndex) null else throw e
    }

    private fun keys(o: JSONObject): Set<String> = o.keys().asSequence().toSet()

    fun newGeneration(): String = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Step [seq] (from 1) of generation [gen]: the item at [index] is now [item]. With the log's first line before it when it is the [first]. */
    fun line(gen: String, seq: Int, index: Int, item: JSONObject, first: Boolean): ByteArray {
        val head = if (first) JSONObject().put("jv", VERSION).put("g", gen).toString() + "\n" else ""
        return (head + JSONObject().put("n", seq).put("i", index).put("item", item).toString() + "\n").toByteArray(Charsets.UTF_8)
    }

    /**
     * [whole] (the queue file, of generation [gen]) with the steps in [log] taken in order. Null when the log is this generation's and cannot be
     * read as exactly that. Throws what a broken line throws (the caller reads all of it as no queue).
     */
    fun replay(whole: QueueData, gen: String, log: File): QueueData? {
        if (gen.isEmpty() || !log.isFile) return whole
        // Whole lines only: what follows the last line end is a step a kill cut short.
        val lines = log.readText().substringBeforeLast('\n', "").split('\n')
        if (lines.first().isEmpty()) return whole
        val head = json(lines, 0) ?: return whole
        require(keys(head) == HEAD) { "not a log" }
        if (head.getString("g") != gen) return whole
        if (head.getInt("jv") != VERSION) return null
        val items = whole.items.toMutableList()
        for (n in 1 until lines.size) {
            val o = json(lines, n) ?: break
            require(keys(o) == STEP && o.getInt("n") == n) { "not the next step" }
            val index = o.getInt("i")
            val item = RestoreQueueFile.itemOf(o.getJSONObject("item"))
            require(index in items.indices && items[index].id == item.id && items[index].size == item.size) { "not this queue's item" }
            items[index] = item
        }
        return whole.copy(items = items)
    }
}
