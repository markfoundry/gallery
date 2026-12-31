package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.rust.RustFormat
import com.markfoundry.sealedbucket.backup.cloud.rust.RustReaders
import org.json.JSONException
import org.json.JSONObject

/**
 * What the bucket knows about one backed-up file, readable only with the keys (spec/FORMAT.md section 5): written in the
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
    /**
     * Made again from the object's own metadata block (see [BucketBackupTarget]): the block holds a cut name and folder and no hash, so a full entry of the
     * same id always beats it in [merge], whatever their times. Written only when true, as `"rb":true`; a reader that does not know it merges by `at`.
     */
    val rebuilt: Boolean = false,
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
        .also { if (rebuilt) it.put("rb", true) }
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

        /**
         * One line, read by the Rust core ([RustReaders.parseLine]): strict JSON only (what Android's lenient parser reads as something else is damage on
         * every platform), types looked at and never coerced (a fraction, an exponent or a number past a `Long` is not a whole number), an id of 64
         * lower-case hex, a JSON null for `h256` "no hash" and an empty one damage, a `v` above this version [Line.Newer]. A lone surrogate, as an escape
         * or in [line] itself, is damage.
         */
        fun parseLine(line: String): Line = when (val r = RustReaders.parseLine(line)) {
            is RustReaders.Line.Ok -> Line.Entry(of(r.entry))
            RustReaders.Line.Newer -> Line.Newer
            RustReaders.Line.Damaged -> Line.Malformed
        }

        internal fun of(e: RustReaders.Entry) = CloudEntry(
            id = e.id,
            name = e.name,
            folder = e.folder,
            mime = e.mime,
            size = e.size,
            modifiedMs = e.modifiedMs,
            takenMs = e.takenMs,
            width = e.width,
            height = e.height,
            privateFolder = e.privateFolder,
            sha256 = e.sha256,
            thumbnail = e.thumbnail,
            atMs = e.atMs,
            rebuilt = e.rebuilt,
        )

        /** The entry of [line], or null for a line of a newer format and for one that is damaged (see [parseLine] to tell them apart). */
        fun fromJson(line: String): CloudEntry? = (parseLine(line) as? Line.Entry)?.entry

        /** [text] without its last [n] code points: never half of a surrogate pair. */
        internal fun dropCodePoints(text: String, n: Int): String {
            val keep = (text.codePointCount(0, text.length) - n).coerceAtLeast(0)
            return text.substring(0, text.offsetByCodePoints(0, keep))
        }

        /** Entries as a plaintext of one JSON line each. */
        fun lines(entries: List<CloudEntry>): ByteArray = entries.joinToString("\n") { it.toJson() }.toByteArray(Charsets.UTF_8)

        fun parseLines(plain: ByteArray): List<CloudEntry> = (Utf8.strict(plain)?.let(::nonBlankLines) ?: emptyList()).mapNotNull(::fromJson)

        /**
         * The lines of [text] that hold something: split on `\n` and nothing else (a bare `\r`, U+0085, U+2028 and the like are inside a line, not between two), and a line is
         * blank only when it is empty or holds nothing but ASCII space, tab and `\r` (a no-break space or an ideographic space is content, so the line is damage).
         */
        internal fun nonBlankLines(text: String): List<String> = text.split('\n').filter { line -> line.any { it != ' ' && it != '\t' && it != '\r' } }

        /**
         * A segment's plaintext: a first line `{"seg":1,"seq":N,"replaces":[...]}`, then the entries. [seq] counts the segments this repository
         * ever wrote (1, 2, 3 ...), so a reader sees a gap where one is gone; [replaces] is for a later format's compaction (a segment that
         * lists the sequence numbers it stands in for): version 1 writes it empty and a reader skips the segments named there. A version 1
         * entry parser does not take the first line for an entry (it has no `id`).
         */
        fun segment(seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList()): ByteArray =
            (JSONObject().put("seg", 1).put("seq", seq).put("replaces", org.json.JSONArray(replaces)).toString() + "\n" + String(lines(entries), Charsets.UTF_8))
                .toByteArray(Charsets.UTF_8)

        /** A segment as read: its sequence number (1 up to [Int.MAX_VALUE]), the numbers it replaces (each in that range too), its entries, and how many of its lines were damaged (the good lines are kept). */
        class Segment(val seq: Int, val replaces: List<Int>, val entries: List<CloudEntry>, val malformed: Int = 0)

        /**
         * A segment's plaintext, read whole by the Rust core in one call ([RustReaders.parseSegment]), or null when it is **unreadable**: bytes that are not
         * UTF-8 (a decode that puts U+FFFD in their place would read two different texts as one), or a first non-blank line that is not the header, a strict
         * JSON object with `"seg"` equal to the integer 1 and a `"seq"` that is an integer of 1 to [Int.MAX_VALUE] (`"replaces"`, when there, an array of
         * such integers). A segment without it is not read as entries with no number: it is counted as unreadable and leaves a gap. Lines are split on `\n`
         * only and blank ones ignored ([nonBlankLines]); the damaged lines after a good header are counted in [Segment.malformed] and the good ones are kept.
         */
        fun parseSegment(plain: ByteArray): Segment? = RustReaders.parseSegment(plain)?.let { s -> Segment(s.seq, s.replaces, s.entries.map(::of), s.damaged) }

        /**
         * The entries of several segments as a reader sees them: one per id, the latest write winning, and the plaintext hash kept from
         * whichever write had one (an entry written for a file found again after a lost ledger has none, and must not erase it).
         */
        fun merge(all: List<CloudEntry>): List<CloudEntry> = all.groupBy { it.id }.values.map { same ->
            // An entry made again from an object's metadata block (a cut name, no hash) never beats a full one, whatever the times say.
            val latest = same.filterNot { it.rebuilt }.ifEmpty { same }.maxByOrNull { it.atMs }!!
            if (latest.sha256 != null) latest else latest.copy(sha256 = same.sortedByDescending { it.atMs }.firstNotNullOfOrNull { it.sha256 })
        }
    }
}

/** The repository's own objects: `repo.json`, the key object `k` and the code-derived check (spec/FORMAT.md sections 2 and 6). */
@SealedBucketInternal
object CloudRepo {
    fun newMaster(): ByteArray = Rng.bytes(32)

    /**
     * Whether [master] can be a master key at all. 32 zero bytes are what a wiped key looks like (a Back press during setup, an older build's
     * half-made repository): a repository wrapping them has files sealed under a key anyone can derive, so such a key is never used, kept or written.
     */
    fun usable(master: ByteArray): Boolean = master.size == 32 && master.any { it != 0.toByte() }

    /** `HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check")`, base64url: proves a typed code is the right one. */
    fun check(code: CloudCode): String = making { RustFormat.repoCheck(code.secret) }

    /** The marker's text. [version] is 1 for every new repository; a repair passes [repairVersion], which is never lower than what the bucket said. */
    fun repoJson(code: CloudCode, version: Int = CloudFormat.VERSION, raisedMs: Long? = null): ByteArray {
        require(version in CloudFormat.VERSION..CloudFormat.MARKER_MAX)
        val o = JSONObject().put("gcb", version).put("check", check(code))
        // `r`: when the marker was raised to 2, by the bucket's clock. Nothing is erased until a day after it; a 2 without it is "just raised".
        if (version == CloudFormat.MARKER_MAX && raisedMs != null && raisedMs >= 0) o.put("r", raisedMs)
        return o.toString().toByteArray()
    }

    /**
     * The version a repair of a missing or damaged [marker] writes: **never lower than the bucket said**. What the marker's text says when that is 1 or 2, and 2 when the
     * index holds a line of format 2 or later ([raises]), so a repair is made only after the index was read in the same run, and the version this device
     * [saved] when it last saw the marker say 2.
     */
    fun repairVersion(marker: ByteArray?, raises: Boolean, saved: Int? = null): Int = making {
        val range = CloudFormat.VERSION..CloudFormat.MARKER_MAX
        RustReaders.repairVersion(marker?.let(::markerVersion)?.takeIf { it in range }, saved?.takeIf { it in range }, raises)
    }

    /**
     * What `repo.json` says: the version, and the check when it has one. **Only a version** decides anything a reader must refuse (a number above 1 is a newer format,
     * whatever else the file holds or lacks), so a file that has no `check` is still a [Repo]. Null when it is not a JSON object with an integer `gcb`: damage, not a
     * newer format. Fields it does not know are ignored. Types are looked at, never coerced (Android's org.json turns a number into a string and a JSON null into "null").
     */
    data class Repo(val version: Int, val check: String?) {
        /** It is the marker [code] writes. */
        fun isFor(code: CloudCode): Boolean = accepted && check == check(code)

        /** A version this reader reads: 1, or 2 (a bucket that holds a deletion). */
        val accepted: Boolean get() = version in CloudFormat.VERSION..CloudFormat.MARKER_MAX
    }

    fun parseRepo(bytes: ByteArray): Repo? = try {
        val text = Utf8.strict(bytes)
        if (text == null || !StrictJson.isValid(text)) null else repoOf(JSONObject(text))
    } catch (e: JSONException) {
        null
    }

    /**
     * The marker a parsed `repo.json` holds: `gcb` must be an `Int` or a `Long` (a fraction or a text is no version), `check` a string or nothing. **A version above `Int` is a
     * newer one** (a `Long` or a `BigInteger` that big is clamped to [Int.MAX_VALUE]), never damage: a marker that says it is of a format far ahead of this one must not be taken for a
     * damaged one and written over.
     */
    internal fun repoOf(o: JSONObject): Repo? {
        val version = when (val g = o.opt("gcb")) {
            is Int -> g
            is Long -> if (g > Int.MAX_VALUE) Int.MAX_VALUE else if (g < Int.MIN_VALUE) null else g.toInt()
            is java.math.BigInteger -> if (g.signum() > 0) Int.MAX_VALUE else null
            else -> null
        }
        return version?.let { Repo(it, o.opt("check") as? String) }
    }

    private val gcbField = Regex("""["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})""")

    /**
     * The version a marker's bytes **say**, or null when they say none. First as strict JSON ([parseRepo]); when that fails (a byte-order mark, a key twice, nesting past the limit,
     * invalid UTF-8, a number as a text) **by looking for the field itself**, so a marker of a newer format that this reader cannot parse is still seen as newer. A number past
     * [Int.MAX_VALUE] is [Int.MAX_VALUE].
     */
    fun markerVersion(bytes: ByteArray): Int? {
        parseRepo(bytes)?.let { return it.version }
        val digits = gcbField.find(String(bytes, Charsets.UTF_8))?.groupValues?.get(1) ?: return null
        val n = java.math.BigInteger(digits)
        return if (n > java.math.BigInteger.valueOf(Int.MAX_VALUE.toLong())) Int.MAX_VALUE else n.toInt()
    }

    /**
     * Whether a marker is of a format newer than this reader's. **A marker that exists and says it is newer is never written over**, however it is spelled: only one that
     * says nothing about a version above 2 (missing, garbage, a text for the version, an old one with another check) is taken for a damaged marker of ours and repaired
     * once the key object opens.
     */
    fun isNewer(bytes: ByteArray): Boolean = (markerVersion(bytes) ?: 0) > CloudFormat.MARKER_MAX

    /** The key object: [master] wrapped by a key made from [code]. */
    fun wrapMaster(code: CloudCode, master: ByteArray): ByteArray = making { RustFormat.sealKeyObject(code.secret, master) }

    /** The master key, or [CloudCryptoException] for a wrong code or a changed object. A key of zeros comes back as it is: callers refuse it ([usable]). */
    fun unwrapMaster(code: CloudCode, keyObject: ByteArray): ByteArray = opening("the key object does not open") { RustFormat.openKeyObject(code.secret, keyObject) }
}
