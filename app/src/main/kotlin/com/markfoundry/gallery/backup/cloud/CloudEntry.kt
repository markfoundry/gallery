package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.hkdfSha256
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONException
import org.json.JSONObject

/**
 * What the bucket knows about one backed-up file, readable only with the keys (docs/CLOUD_BACKUP.md section 5): written in the
 * object's own metadata block and in an index segment. [sha256] is null in the block (the hash is only known after the last
 * byte) and for a file found by `HEAD` after a lost ledger.
 */
data class CloudEntry(
    val id: String,
    val name: String,
    val folder: String,
    val mime: String,
    val size: Long,
    val modifiedMs: Long,
    val takenMs: Long,
    val width: Int,
    val height: Int,
    val privateFolder: Boolean,
    val sha256: String?,
    val thumbnail: Boolean,
    val atMs: Long,
) {
    fun toJson(withHash: Boolean = true): String = JSONObject()
        .put("v", CloudFormat.VERSION)
        .put("id", id)
        .put("n", name)
        .put("d", folder)
        .put("m", mime)
        .put("s", size)
        .put("mod", modifiedMs)
        .put("t", takenMs)
        .put("w", width)
        .put("h", height)
        .put("p", privateFolder)
        .also { if (withHash && sha256 != null) it.put("h256", sha256) }
        .put("th", thumbnail)
        .put("at", atMs)
        .toString()

    /** The JSON for the 2048-byte metadata block: the hash is left out, and a long folder, then a long name, is cut to fit. */
    fun blockJson(): ByteArray {
        var e = copy(sha256 = null)
        var json = e.toJson().toByteArray(Charsets.UTF_8)
        if (json.size > MAX_BLOCK_JSON) {
            e = e.copy(folder = "")
            json = e.toJson().toByteArray(Charsets.UTF_8)
        }
        while (json.size > MAX_BLOCK_JSON && e.name.isNotEmpty()) {
            e = e.copy(name = dropCodePoints(e.name, 8))
            json = e.toJson().toByteArray(Charsets.UTF_8)
        }
        return json
    }

    companion object {
        const val MAX_BLOCK_JSON = CloudFormat.META_PLAIN - 2

        /** What one line of a segment is. */
        sealed interface Line {
            class Entry(val entry: CloudEntry) : Line

            /** A line of a newer format: skipped, never guessed at, and not damage. */
            data object Newer : Line

            /** Not JSON, or without the fields every entry has (`id`, `n`, `s`): damage. */
            data object Malformed : Line
        }

        fun parseLine(line: String): Line = try {
            val o = JSONObject(line)
            // A line of a newer format is not an entry of this one: skipped, never guessed at.
            if (o.optInt("v", 1) > CloudFormat.VERSION) {
                Line.Newer
            } else Line.Entry(
                CloudEntry(
                    id = o.getString("id"),
                    name = o.getString("n"),
                    folder = o.optString("d"),
                    mime = o.optString("m"),
                    size = o.getLong("s"),
                    modifiedMs = o.optLong("mod"),
                    takenMs = o.optLong("t"),
                    width = o.optInt("w"),
                    height = o.optInt("h"),
                    privateFolder = o.optBoolean("p"),
                    // A JSON null is "no hash", never the text "null".
                    sha256 = if (o.isNull("h256")) null else o.getString("h256").takeIf { it.isNotEmpty() },
                    thumbnail = o.optBoolean("th"),
                    atMs = o.optLong("at"),
                ),
            )
        } catch (e: JSONException) {
            Line.Malformed
        }

        /** The entry of [line], or null for a line of a newer format and for one that is damaged (see [parseLine] to tell them apart). */
        fun fromJson(line: String): CloudEntry? = (parseLine(line) as? Line.Entry)?.entry

        /** [text] without its last [n] code points: never half of a surrogate pair. */
        internal fun dropCodePoints(text: String, n: Int): String {
            val keep = (text.codePointCount(0, text.length) - n).coerceAtLeast(0)
            return text.substring(0, text.offsetByCodePoints(0, keep))
        }

        /** Entries as a plaintext of one JSON line each. */
        fun lines(entries: List<CloudEntry>): ByteArray = entries.joinToString("\n") { it.toJson() }.toByteArray(Charsets.UTF_8)

        fun parseLines(plain: ByteArray): List<CloudEntry> = String(plain, Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.mapNotNull(::fromJson).toList()

        /**
         * A segment's plaintext: a first line `{"seg":1,"seq":N,"replaces":[...]}`, then the entries. [seq] counts the segments this repository
         * ever wrote (1, 2, 3 ...), so a reader sees a gap where one is gone; [replaces] is for a later format's compaction (a segment that
         * lists the sequence numbers it stands in for): version 1 writes it empty and a reader skips the segments named there. A version 1
         * entry parser does not take the first line for an entry (it has no `id`).
         */
        fun segment(seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList()): ByteArray =
            (JSONObject().put("seg", 1).put("seq", seq).put("replaces", org.json.JSONArray(replaces)).toString() + "\n" + String(lines(entries), Charsets.UTF_8))
                .toByteArray(Charsets.UTF_8)

        /** A segment as read: its sequence number (0 when it has none), the numbers it replaces, its entries, and how many of its lines were damaged. */
        class Segment(val seq: Int, val replaces: List<Int>, val entries: List<CloudEntry>, val malformed: Int = 0)

        fun parseSegment(plain: ByteArray): Segment {
            val first = String(plain, Charsets.UTF_8).lineSequence().firstOrNull { it.isNotBlank() }
            val head = try {
                first?.let(::JSONObject)?.takeIf { it.has("seg") }
            } catch (e: JSONException) {
                null
            }
            val replaces = head?.optJSONArray("replaces")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()
            val parsed = String(plain, Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.drop(if (head != null) 1 else 0).map(::parseLine).toList()
            return Segment(head?.optInt("seq") ?: 0, replaces, parsed.mapNotNull { (it as? Line.Entry)?.entry }, parsed.count { it === Line.Malformed })
        }

        /**
         * The entries of several segments as a reader sees them: one per id, the latest write winning, and the plaintext hash kept from
         * whichever write had one (an entry written for a file found again after a lost ledger has none, and must not erase it).
         */
        fun merge(all: List<CloudEntry>): List<CloudEntry> = all.groupBy { it.id }.values.map { same ->
            val latest = same.maxByOrNull { it.atMs }!!
            if (latest.sha256 != null) latest else latest.copy(sha256 = same.sortedByDescending { it.atMs }.firstNotNullOfOrNull { it.sha256 })
        }
    }
}

/** The repository's own objects: `repo.json`, the key object `k` and the code-derived check (docs/CLOUD_BACKUP.md sections 2 and 6). */
object CloudRepo {
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    fun newMaster(): ByteArray = com.markfoundry.gallery.vault.Rng.bytes(32)

    /**
     * Whether [master] can be a master key at all. 32 zero bytes are what a wiped key looks like (a Back press during setup, an older build's
     * half-made repository): a repository wrapping them has files sealed under a key anyone can derive, so such a key is never used, kept or written.
     */
    fun usable(master: ByteArray): Boolean = master.size == 32 && master.any { it != 0.toByte() }

    /** `HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check")`, base64url: proves a typed code is the right one. */
    fun check(code: CloudCode): String {
        val key = hkdfSha256(code.secret, "gcb1".toByteArray(), "gcb1/check".toByteArray(), 32)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return b64.encodeToString(mac.doFinal("gcb1 key check".toByteArray()))
        } finally {
            key.fill(0)
        }
    }

    fun repoJson(code: CloudCode): ByteArray = JSONObject().put("gcb", CloudFormat.VERSION).put("check", check(code)).toString().toByteArray()

    /**
     * What `repo.json` says: the version, and the check when it has one. **Only a version** decides anything a reader must refuse (a number above 1 is a newer format,
     * whatever else the file holds or lacks), so a file that has no `check` is still a [Repo]. Null when it is not a JSON object with an integer `gcb`: damage, not a
     * newer format. Fields it does not know are ignored. Types are looked at, never coerced (Android's org.json turns a number into a string and a JSON null into "null").
     */
    data class Repo(val version: Int, val check: String?) {
        /** It is the marker [code] writes. */
        fun isFor(code: CloudCode): Boolean = version == CloudFormat.VERSION && check == check(code)
    }

    fun parseRepo(bytes: ByteArray): Repo? = try {
        val o = JSONObject(String(bytes, Charsets.UTF_8))
        val version = when (val g = o.opt("gcb")) {
            is Int -> g
            is Long -> if (g in Int.MIN_VALUE..Int.MAX_VALUE) g.toInt() else null
            else -> null
        }
        version?.let { Repo(it, o.opt("check") as? String) }
    } catch (e: JSONException) {
        null
    }

    /** The key object: [master] wrapped by a key made from [code]. */
    fun wrapMaster(code: CloudCode, master: ByteArray): ByteArray =
        CloudSeal.seal(code.secret, CloudFormat.KIND_KEY, CloudFormat.NO_ID, byteArrayOf(CloudFormat.VERSION.toByte()) + master)

    /** The master key, or [CloudCryptoException] for a wrong code or a changed object. */
    fun unwrapMaster(code: CloudCode, keyObject: ByteArray): ByteArray {
        val plain = CloudSeal.open(code.secret, CloudFormat.KIND_KEY, CloudFormat.NO_ID, keyObject)
        if (plain.size != 33 || plain[0].toInt() != CloudFormat.VERSION) throw CloudCryptoException("the key object is not one of ours")
        return plain.copyOfRange(1, 33)
    }
}
