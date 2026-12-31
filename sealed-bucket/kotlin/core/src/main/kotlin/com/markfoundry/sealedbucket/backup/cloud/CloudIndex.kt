package com.markfoundry.sealedbucket.backup.cloud

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * What reading the bucket's index found: the merged entries of the **live** ids, the ids a tombstone decides, and what is wrong with it (spec/FORMAT.md
 * section 5, spec/CLOUD_DELETE.md sections 3.3 to 3.5).
 */
@SealedBucketInternal
class IndexRead(
    /** The entry shown for each live id. An id deleted from the backup is not here: it is in [deleted]. */
    val entries: List<CloudEntry>,
    /** Segments listed in the bucket. */
    val segments: Int,
    /** Segments that did not open or did not parse: entries may be missing with them. */
    val unreadable: Int,
    /** Sequence numbers from 1 to the highest seen that no segment carries (a segment is gone), minus those another segment replaces. */
    val gaps: List<Int>,
    val maxSeq: Int,
    /** Segments that carry a sequence number another segment carries too (a warning: both are read and merged, none is dropped silently). */
    val duplicateSeqs: Int = 0,
    /** Objects under `x/` whose name is not a segment's (a placeholder, a stray file): a warning. They are counted and left alone, and never read (not even fetched). */
    val strays: Int = 0,
    /**
     * Lines of the segments that were read that are not entries (and not a newer format's, which are skipped on purpose): each is damage, counted **on top of** the segments
     * that did not open, because a segment that opens with three bad lines has lost three entries and not one segment.
     */
    val badLines: Int = 0,
    /**
     * The ids deleted from the backup (a tombstone later than every entry of the id): not in the library, never a loss when their object is gone, never
     * adopted again from an object left in the bucket.
     */
    val deleted: List<Deleted> = emptyList(),
    /** Lines of a later format or of a kind this reader does not know: skipped and counted, because it cannot say what they do. */
    val newer: Int = 0,
    /** The damaged `del` lines among [badLines]: deletions that could not be read, so they delete nothing. */
    val damagedTombstones: Int = 0,
    /** A line whose `v` is an integer of 2 or more was read. */
    val raisesMarker: Boolean = false,
    /** The names (32 hex characters) of the segments listed, so a later look reads only the new ones ([CloudIndex.newTombstones]). */
    val names: Set<String> = emptySet(),
    /** The bytes of the segments this read fetched. */
    val bytes: Long = 0,
    /** Every line of every id as this read merged them: what a writer and the purge decide from. Null only for a read made by hand in a test. */
    val view: IndexView? = null,
    /**
     * Each segment that was read, with the provider's last-modified time of its object (one with no time that can be read is given the earliest time there is:
     * everything of its ids then counts as written after it, and nothing of them is erased).
     */
    val segmentsAt: List<SegmentAt> = emptyList(),
)

/**
 * The index of what is in the bucket, written as small encrypted segments (spec/FORMAT.md section 5). An entry is put in a
 * local journal, sealed, **after** its object is complete and its length checked, and a run that dies in between is recovered from the
 * bucket's own object list and the object's metadata block. A segment is up to [SEGMENT] entries, numbered from 1 ([CloudState.nextSeq]);
 * [flush] is asked every [FLUSH_EVERY] files and at the end of a run. The journal holds nothing readable (each entry is sealed with a key
 * made from the master key). [journal] null: no file (a test that does not need one).
 */
@SealedBucketInternal
class CloudIndex(
    private val s3: S3Client,
    private val keys: CloudKeys,
    private val journal: File?,
    private val state: CloudState = CloudState(null),
    private val random: () -> ByteArray = { Rng.bytes(16) },
    /** [CloudKeys.stamp] of the destination: the journal's records are sealed for it, so another place's or another key's are not read. */
    stamp: String = "",
) {
    private val ad = "gcb1/journal/$stamp".toByteArray()
    private val pending = ArrayList<CloudEntry>()

    /** Tombstones that wait in the journal ([bury]): stored only by [flushRemoval], never by a backup's [flush]. */
    private val graves = ArrayList<Tombstone>()
    private var loaded = false
    private var known: MutableSet<String>? = null
    private var numbersChecked = false

    /**
     * Reads the journal: every record that opens, in the order written. **A record that does not open is skipped, and the reading goes on a byte at
     * a time until the next one that does** (a record is its length, then the sealed entry, so a position is a record only when its entry opens with
     * the journal key: nothing else is taken for one). A kill in the middle of a write leaves a cut record whose length would swallow the records
     * written after it; a changed or foreign record, or bytes that are no record at all, are passed over the same way. The records after any of them are read.
     */
    private fun load() {
        if (loaded) return
        if (journal == null || !journal.isFile) {
            loaded = true
            return
        }
        // Read, and gone through to the end, before it is called loaded: a journal that cannot be read now throws here at every question, and is never taken for an empty one
        // (whose next rewrite would drop the entries it did not read).
        val bytes = journal.readBytes()
        val key = keys.journal()
        try {
            var at = 0
            while (at + 4 <= bytes.size) {
                val end = recordAt(bytes, at, key)
                at = if (end < 0) at + 1 else end
            }
            loaded = true
        } finally {
            key.fill(0)
            // A reading that did not get to its end is done again from the start at the next question: nothing of it is kept twice.
            if (!loaded) {
                pending.clear()
                graves.clear()
            }
        }
    }

    /** The end of the record that begins at [at] (its entry, when it parses, is added to [pending]), or -1 when no record opens there. */
    private fun recordAt(bytes: ByteArray, at: Int, key: ByteArray): Int {
        val n = java.nio.ByteBuffer.wrap(bytes, at, 4).int
        if (n !in 1..MAX_RECORD || at + 4 + n > bytes.size) return -1
        val plain = try {
            Gcm.open(key, bytes.copyOfRange(at + 4, at + 4 + n), ad)
        } catch (_: GeneralSecurityException) {
            return -1
        }
        val line = String(plain, Charsets.UTF_8)
        // A record is an entry or a tombstone; anything else (a line of a later build) is passed over.
        CloudEntry.fromJson(line)?.let(pending::add) ?: Tombstone.fromJson(line)?.let(graves::add)
        return at + 4 + n
    }

    /**
     * What was read of the journal is given up: the next question reads the file again. For a holder that outlives other work on the same journal (the
     * removal writer, kept across a backup), called with that work shut out: a rewrite from what was read before would drop what a backup left since.
     */
    @Synchronized
    fun reopen() {
        pending.clear()
        graves.clear()
        known = null
        numbersChecked = false
        loaded = false
    }

    @Synchronized
    fun pendingCount(): Int {
        load()
        return pending.size
    }

    /** The tombstones that wait in the journal. */
    @Synchronized
    fun graves(): List<Tombstone> {
        load()
        return graves.toList()
    }

    /**
     * Puts a tombstone in the journal (and makes it durable): its id is deleted from the backup once its segment is stored ([flushRemoval]). **Called by
     * the removal writer alone** (a source scan holds that), after the request was saved in its own queue and the marker read back as 2.
     */
    @Synchronized
    fun bury(t: Tombstone) {
        load()
        require(Purge.isId(t.id) && t.atMs >= 0 && t.purgeAfterMs >= t.atMs && t.atMs < Long.MAX_VALUE - 1) { "not a tombstone a writer may write" }
        append(t.toJson())
        graves += t
    }

    /** Puts [entry] in the journal (and makes it durable). */
    @Synchronized
    fun add(entry: CloudEntry) {
        load()
        append(entry.toJson())
        pending += entry
        // An entry made again from an object's own block (a cut name, no hash) does not make the file "indexed": the full entry of a file found again is still wanted.
        if (!entry.rebuilt) known?.add(entry.id)
    }

    /** One record: its length, then the line's JSON sealed with the journal key. */
    private fun record(line: String, key: ByteArray): ByteArray {
        val blob = Gcm.seal(key, line.toByteArray(Charsets.UTF_8), ad)
        return java.nio.ByteBuffer.allocate(4).putInt(blob.size).array() + blob
    }

    private fun append(line: String) {
        val file = journal ?: return
        file.parentFile?.mkdirs()
        val key = keys.journal()
        try {
            FileOutputStream(file, true).use { out ->
                out.write(record(line, key))
                out.fd.sync()
            }
        } finally {
            key.fill(0)
        }
    }

    /**
     * The journal as [pending] now holds it, put in place whole: written beside it, made durable, then renamed over it, so a kill at any
     * moment leaves the old journal or the new one and never a missing or half-written one (the entries it holds are the only record of
     * files whose objects are already in the bucket).
     */
    private fun rewrite() {
        val file = journal ?: return
        val next = File(file.parentFile, file.name + ".tmp")
        val key = keys.journal()
        try {
            FileOutputStream(next).use { out ->
                for (e in pending) out.write(record(e.toJson(), key))
                for (t in graves) out.write(record(t.toJson(), key))
                out.fd.sync()
            }
        } finally {
            key.fill(0)
        }
        if (!next.renameTo(file)) throw IOException("could not replace the index journal")
    }

    /**
     * Uploads what the journal holds as numbered segments (256 entries at most each) and empties the journal as each is stored. A
     * failure leaves the rest in the journal for the next time, and throws.
     *
     * **No tombstone is stored here**: a line of format 2 is never written under a marker that may say 1 (spec/CLOUD_DELETE.md section 3.7), so a
     * backup run stores its entries and leaves a tombstone that waits in the journal for the removal that put it there ([flushRemoval]).
     */
    @Synchronized
    fun flush() {
        load()
        if (pending.isEmpty()) return
        numbers()
        while (pending.isNotEmpty()) {
            val batch = pending.take(SEGMENT)
            store(batch, emptyList())
            repeat(batch.size) { pending.removeAt(0) }
            rewrite()
        }
    }

    /**
     * The removal writer's own flush, **at once** and not at the next 200 files: [putBacks] (entries written again, later than their tombstones) and
     * every tombstone the journal holds, as numbered segments. The caller read the marker back as 2 in this run. The backup's own waiting entries
     * are not stored here: they wait for the backup's flush, which first looks for ids deleted since ([newTombstones]). A failure throws; the
     * tombstones not yet stored stay in the journal.
     */
    @Synchronized
    fun flushRemoval(putBacks: List<CloudEntry>) {
        load()
        if (putBacks.isEmpty() && graves.isEmpty()) return
        numbers()
        val entries = ArrayList(putBacks)
        while (entries.isNotEmpty() || graves.isNotEmpty()) {
            val batch = entries.take(SEGMENT)
            val dead = graves.take(SEGMENT - batch.size)
            store(batch, dead)
            repeat(batch.size) { entries.removeAt(0) }
            repeat(dead.size) { graves.removeAt(0) }
            rewrite()
        }
    }

    /** The number the next segment gets is known, and is this bucket's. */
    private fun numbers() {
        // A folder whose segments were deleted while its key object was kept (only o/ and x/ wiped) has no segment to number from: this phone's old numbers would leave every
        // number below the first one it writes as a gap, for good. Looked at once per index (one request), only when this phone has numbers to forget.
        if (!numbersChecked) {
            numbersChecked = true
            if (state.seqKnown() && state.nextSeq() > 1 && s3.list("x/", maxKeys = 1).objects.isEmpty()) state.restartSequence()
        }
        // A phone that never looked at the bucket's own segments (a new phone, or a lost state file) must not number from 1.
        if (!state.seqKnown()) state.setNextSeq(read().maxSeq + 1)
    }

    /** One segment of [batch] and [dead], sealed under a new name and stored; its number is spent only once it is. */
    private fun store(batch: List<CloudEntry>, dead: List<Tombstone>) {
        val seq = state.nextSeq()
        // The segment's own name goes into its key and its authentication: a segment moved to another name, or two swapped, does not open.
        val name = random()
        val master = keys.master()
        val sealed = try {
            CloudSeal.seal(master, CloudFormat.KIND_INDEX, segmentId(name), segmentOf(seq, batch, dead))
        } finally {
            master.fill(0)
        }
        s3.put("x/" + CloudKeys.hex(name), sealed)
        // The number is spent only once the segment is stored: a failed upload leaves no gap.
        state.setNextSeq(seq + 1)
    }

    /** A segment's plaintext: the first line, the entries, then the tombstones, one line each. */
    private fun segmentOf(seq: Int, entries: List<CloudEntry>, dead: List<Tombstone>): ByteArray =
        if (dead.isEmpty()) CloudEntry.segment(seq, entries) else (String(CloudEntry.segment(seq, emptyList()), Charsets.UTF_8).trimEnd('\n') + "\n" + (entries.map { it.toJson() } + dead.map { it.toJson() }).joinToString("\n")).toByteArray(Charsets.UTF_8)

    /**
     * Every segment of the bucket, read by the format 2 rules ([IndexView]): the merged entries and what is wrong. Nothing is skipped without being counted. **A segment whose number another
     * segment lists in `replaces` is not read for its entries** (the one that replaces it stands in for it), and that number is not a gap.
     */
    fun read(): IndexRead {
        val segments = ArrayList<Segment2>()
        val at = ArrayList<SegmentAt>()
        var unreadable = 0
        var strays = 0
        var fetched = 0L
        val listed = s3.listAll("x/")
        val master = keys.master()
        try {
            for (o in listed) {
                // An object under x/ whose name is not a segment's name (16 bytes in lower-case hex) is not ours: a warning, counted, and **not fetched** (it may be as big as
                // anyone made it); the name is looked at before any read.
                val id = segmentId(o.key.removePrefix("x/"))
                if (id == null) {
                    strays++
                    continue
                }
                val bytes = s3.get(o.key)
                if (bytes == null) {
                    unreadable++
                    continue
                }
                fetched += bytes.size
                try {
                    // A segment with no valid first line (the header) is unreadable: it leaves a gap, and its lines are not taken for entries.
                    val seg = IndexView.parseSegment(CloudSeal.open(master, CloudFormat.KIND_INDEX, id, bytes))
                    if (seg == null) {
                        unreadable++
                        continue
                    }
                    segments += seg
                    at += SegmentAt(seg, o.modifiedMs ?: Long.MIN_VALUE)
                } catch (_: CloudCryptoException) {
                    unreadable++
                }
            }
        } finally {
            master.fill(0)
        }
        val seqs = segments.map { it.seq }
        val replaced = segments.flatMapTo(HashSet()) { seg -> seg.replaces.filter { it != seg.seq } }
        val max = seqs.maxOrNull() ?: 0
        val gaps = (1..max).filter { it !in seqs && it !in replaced }
        // The format 2 view: an id a tombstone decides is not an entry. A damaged line (a damaged tombstone is one) is counted by its lines; a line this
        // reader skips is counted apart; a segment another one replaces is not read, so its lines are not counted.
        // The segments that did not open are part of the view (as nothing read): what a purge decides from must know of them.
        val view = IndexView.of(segments + List<Segment2?>(unreadable) { null })
        return IndexRead(
            view.live, listed.size, unreadable, gaps, max, duplicateSeqs = seqs.size - seqs.toSet().size, strays = strays, badLines = view.badLines,
            deleted = view.deleted, newer = view.newer, damagedTombstones = view.damagedTombstones, raisesMarker = view.raisesMarker,
            names = listed.mapNotNullTo(HashSet()) { o -> o.key.removePrefix("x/").takeIf { segmentId(it) != null } },
            bytes = fetched, view = view, segmentsAt = at,
        )
    }

    /**
     * The ids that have a tombstone in a segment the bucket lists now and [seen] does not name (spec/CLOUD_DELETE.md section 5.3: read again before
     * each segment a run uploads), each with the latest time a tombstone gives it. The names read are added to [seen] **only once every one was read**:
     * a look cut short by a request that fails gives nothing and marks nothing, so the next look reads them all again. A new segment that is not
     * there now is not marked either.
     */
    fun newTombstones(seen: MutableSet<String>): Map<String, Long> {
        val out = HashMap<String, Long>()
        val read = ArrayList<String>()
        val master = keys.master()
        try {
            for (o in s3.listAll("x/")) {
                val name = o.key.removePrefix("x/")
                val id = segmentId(name) ?: continue
                if (name in seen) continue
                val bytes = s3.get(o.key) ?: continue
                val seg = try {
                    IndexView.parseSegment(CloudSeal.open(master, CloudFormat.KIND_INDEX, id, bytes))
                } catch (_: CloudCryptoException) {
                    null
                }
                seg?.tombstones?.forEach { t -> out.merge(t.id, t.atMs, ::maxOf) }
                read += name
            }
        } finally {
            master.fill(0)
        }
        seen += read
        return out
    }

    /** Takes the entries of [ids] out of the journal before they are stored: an id deleted on another device since this run read the list. Returns how many went. */
    @Synchronized
    fun drop(ids: Set<String>): Int {
        load()
        val before = pending.size
        if (pending.removeAll { it.id in ids }) rewrite()
        return before - pending.size
    }

    /** The merged entries of the bucket's index (a reader's view); see [read] for what it could not read. */
    fun readAll(): List<CloudEntry> = read().entries

    /** The ids a reader of the bucket already found (a reconcile read them): [ensureIndexed] need not read the segments again. */
    @Synchronized
    fun seed(ids: Collection<String>) {
        load()
        val set = known ?: HashSet<String>().also { known = it }
        set.addAll(ids)
        pending.filterNot { it.rebuilt }.mapTo(set) { it.id }
    }

    /** Adds [entry] unless the bucket's index (or this run's journal) has its id already. Reads the segments once. */
    @Synchronized
    fun ensureIndexed(entry: CloudEntry) {
        load()
        val ids = known ?: HashSet<String>().also { set ->
            // An entry that was only made again from an object's own block (a cut name, no hash) does not count: a full one is still wanted.
            readAll().filterNot { it.rebuilt }.mapTo(set) { it.id }
            pending.filterNot { it.rebuilt }.mapTo(set) { it.id }
            known = set
        }
        if (entry.id !in ids) add(entry)
    }

    companion object {
        /** What a segment's name binds in its key and its authentication: the 16 bytes of the name, then 16 zero bytes (32, as every object's id field). */
        fun segmentId(name: ByteArray): ByteArray = name.copyOf(CloudFormat.ID_BYTES).also { require(name.size == 16) }

        /** [segmentId] of a name in hex (`x/<32 hex>` without `x/`), or null when it is not one. */
        fun segmentId(nameHex: String): ByteArray? = CloudKeys.fromHex(nameHex)?.takeIf { it.size == 16 }?.let(::segmentId)

        const val SEGMENT = 256
        const val FLUSH_EVERY = 200
        private const val MAX_RECORD = 64 * 1024
    }
}
