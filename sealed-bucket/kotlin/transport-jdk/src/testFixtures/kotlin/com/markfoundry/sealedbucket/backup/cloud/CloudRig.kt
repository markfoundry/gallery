package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.FakeS3Server
import com.markfoundry.sealedbucket.net.JdkTransport
import com.markfoundry.sealedbucket.net.LoopbackNet
import java.io.File

/** A cloud destination wired to a [FakeS3Server]: keys, the S3 client, the index, and a target that can be made again (a "restart"). */
class CloudRig(val dir: File, val server: FakeS3Server = FakeS3Server(), val prefix: String = "") : AutoCloseable {
    val code: CloudCode = CloudCode.generate()
    val master: ByteArray = CloudRepo.newMaster()
    val keys = CloudKeys(master)
    @Volatile var consent = true
    @Volatile var stopped = false
    val sleeps = java.util.concurrent.CopyOnWriteArrayList<Long>()
    val journal = File(dir, "cloud-index.journal")
    val stateFile = File(dir, "cloud-state.json")
    var nowMs = 1_700_000_000_000L + 30L * 24 * 3_600_000
    private val transport = LoopbackNet.transport()

    /** The phone's clock as the gateway sees it: the real one, unless a test sets [clockOffsetMs]. */
    @Volatile var clockOffsetMs = 0L

    fun gateway(credentials: com.markfoundry.sealedbucket.net.BucketCredentials = server.credentials, transport: JdkTransport = this.transport) =
        BucketGateway(LoopbackNet.bucketPolicy("127.0.0.1", server.bucket, server.port), transport, { _, _ -> consent }, { credentials }, server.region, { System.currentTimeMillis() + clockOffsetMs })

    /** The ledger id of this rig's destination (what [target] files under). */
    val targetId: String get() = com.markfoundry.sealedbucket.backup.BackupTargetIds.cloud("127.0.0.1", server.bucket, prefix)

    /**
     * A read-only session of this bucket, made as `Repository.reader` makes one: every client with a transport of its own (a cancel is for good, and
     * must not end the rig's other clients) and the tries the reader asks for, and **copies** of the keys and the code (the reader wipes its own).
     */
    fun reader(
        link: () -> com.markfoundry.sealedbucket.backup.cloud.library.Link = { com.markfoundry.sealedbucket.backup.cloud.library.Link.UNMETERED },
        code: CloudCode = this.code.copy(),
        master: ByteArray = this.master,
        lostIds: Set<String> = emptySet(),
        /** How a client waits between two tries: by default it only counts the wait (tests stay quick); a test of a real wait passes Thread.sleep. */
        sleep: ((Long) -> Unit)? = null,
    ): com.markfoundry.sealedbucket.backup.cloud.library.CloudReader {
        val keys = CloudKeys(master)
        return com.markfoundry.sealedbucket.backup.cloud.library.CloudReader(
            makeClient = { stop, tries ->
                S3Client(gateway(transport = LoopbackNet.transport()), prefix, stop = { stopped || stop() }, sleep = sleep ?: { sleeps += it }, maxTries = tries, now = { System.currentTimeMillis() + sleeps.sum() })
            },
            keys = keys, code = code, stamp = keys.stamp(targetId), targetId = targetId, link = link, lostIds = lostIds,
        )
    }

    /** The client's time is the real one plus every wait it asked for: a retry that waits does not make a second request "quick". */
    fun s3(credentials: com.markfoundry.sealedbucket.net.BucketCredentials = server.credentials, log: CoreLog = CoreLog.None) =
        S3Client(gateway(credentials), prefix, stop = { stopped }, sleep = { sleeps += it }, now = { System.currentTimeMillis() + sleeps.sum() }, log = log)

    /** What a run's state file holds, read fresh (a "restart" reads it again). */
    fun state() = CloudState(stateFile)

    /** What setup writes: `repo.json` and the key object. */
    fun writeRepo() {
        server.objects[prefix + "repo.json"] = FakeS3Server.Stored(CloudRepo.repoJson(code), emptyMap())
        server.objects[prefix + "k"] = FakeS3Server.Stored(CloudRepo.wrapMaster(code, master), emptyMap())
    }

    fun index(s3: S3Client = s3(), state: CloudState = state()) = CloudIndex(s3, keys, journal, state)

    fun target(
        thumbnails: ThumbnailMaker = ThumbnailMaker { byteArrayOf(1, 2, 3, 4, 5) },
        code: CloudCode = this.code,
        flushEvery: Int = CloudIndex.FLUSH_EVERY,
        isPrivate: (com.markfoundry.sealedbucket.domain.BackupSource) -> Boolean = { false },
        s3: S3Client = s3(),
        keys: CloudKeys = this.keys,
        adoptAtMost: Int = 500,
        /** Files uploaded at once: as many as the app uploads, unless a test pins one for what it counts. */
        uploads: Int = BucketBackupTarget.DEFAULT_UPLOADS,
        /** What the run reads to skip files the bucket holds (13.14), on as a phone has it; null: "Skip files already backed up" off. */
        contents: ContentSource? = contents(),
        /** When the cloud library last saw files no segment names, as the phone reads it from the library's saved list (`Repository.backupTarget`). */
        unlistedAt: () -> Long = { 0L },
        /** Not given, as a phone does not give it: the target's own default (a file is never skipped against an entry made again from a block). */
        readBackHolders: Boolean? = null,
    ): BucketBackupTarget {
        val state = state()
        if (readBackHolders != null) return BucketBackupTarget(
            s3, keys, code, index(s3, state), state, thumbnails, isPrivate, CloudDestination("127.0.0.1", server.bucket, prefix), { nowMs }, flushEvery, adoptAtMost, uploads, contents,
            unlistedAt = unlistedAt, readBackHolders = readBackHolders,
        )
        return BucketBackupTarget(
            s3, keys, code, index(s3, state), state, thumbnails, isPrivate, CloudDestination("127.0.0.1", server.bucket, prefix), { nowMs }, flushEvery, adoptAtMost, uploads, contents,
            unlistedAt = unlistedAt,
        )
    }

    /**
     * Puts an original of [size] bytes straight into the bucket as `o/<id>` (not a request), sealed as a run seals it with [entry] in its own block,
     * and no index entry: what a killed run or a lost segment leaves. Returns the id.
     */
    fun putObject(entry: CloudEntry): String {
        val out = java.io.ByteArrayOutputStream()
        val sealing = SealingOutputStream.fresh(out, master, CloudFormat.KIND_ORIGINAL, CloudKeys.fromHex(entry.id)!!, entry.blockJson(), entry.size)
        sealing.write(ByteArray(entry.size.toInt()) { (it + entry.size).toByte() })
        sealing.finishStream()
        server.objects[prefix + "o/" + entry.id] = FakeS3Server.Stored(out.toByteArray(), emptyMap())
        return entry.id
    }

    /**
     * Puts one more index segment straight into the bucket (not a request), numbered after the highest one there, holding [lines] as they are: what
     * another device's writer leaves (a tombstone of format 2, a line of a later format). Returns its object name.
     */
    fun putSegment(vararg lines: String): String {
        val seq = index().read().maxSeq + 1
        val name = "%032x".format(1_000_000 + seq)
        val plain = (listOf("""{"seg":1,"seq":$seq,"replaces":[]}""") + lines).joinToString("\n").toByteArray()
        server.objects[prefix + "x/$name"] = FakeS3Server.Stored(CloudSeal.seal(master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain), emptyMap())
        return "x/$name"
    }

    val removalsFile = File(dir, "cloud-removals.json")
    val removedFile = File(dir, "cloud-removed.json")

    /** The writer of deletions over this rig's files, made again (a "restart" reads its queue and records again). [place]: what its files are stamped for. */
    fun removals(
        ledger: com.markfoundry.sealedbucket.backup.BackupLedger,
        phoneNow: () -> Long = { nowMs },
        running: com.markfoundry.sealedbucket.backup.BackupRunning = com.markfoundry.sealedbucket.backup.BackupRunning(),
        settled: RemovalSettled = RemovalSettled.None,
        s3: S3Client = s3(),
        place: String = targetId,
    ): Removals {
        val state = state()
        val stamp = keys.stamp(place)
        return Removals(s3, keys, code, index(s3, state), state, RemovalQueue(removalsFile, keys, stamp), RemovalState(removedFile, stamp), ledger, targetId, server.credentials.keyId, phoneNow, running, settled)
    }

    /** A format 2 tombstone line (spec/CLOUD_DELETE.md section 3.1). */
    fun tombstone(id: String, atMs: Long, purgeAfterMs: Long): String = """{"v":2,"k":"del","id":"$id","at":$atMs,"pa":$purgeAfterMs}"""

    /** The library's saved list of this rig's destination, as the phone keeps it in `no_backup/cloud-library`. */
    fun segmentCache(reader: com.markfoundry.sealedbucket.backup.cloud.library.CloudReader) =
        com.markfoundry.sealedbucket.backup.cloud.library.SegmentCache(File(dir, "cloud-library"), reader.stamp) { Long.MAX_VALUE }

    /** What a run reads to skip files the bucket holds, as `Repository.backupTarget` wires it: the library's index over a session of its own. */
    fun contents(link: () -> com.markfoundry.sealedbucket.backup.cloud.library.Link = { com.markfoundry.sealedbucket.backup.cloud.library.Link.UNMETERED }): com.markfoundry.sealedbucket.backup.cloud.library.LibraryContents {
        val r = reader(link = link)
        return com.markfoundry.sealedbucket.backup.cloud.library.LibraryContents(r, com.markfoundry.sealedbucket.backup.cloud.library.LibraryIndex(r, segmentCache(r)))
    }

    override fun close() = server.close()

    // ------------------------------------------------------------------------------------------------ reading it back

    fun objectBytes(name: String): ByteArray = server.objects.getValue(prefix + name).bytes

    /** The content of the original filed under [idHex], decrypted with the master key by the JCA reader ([JcaKit]), not by the Rust layer that wrote it. */
    fun openOriginal(idHex: String): ByteArray {
        val bytes = objectBytes("o/$idHex")
        val id = CloudKeys.fromHex(idHex)!!
        val header = bytes.copyOf(CloudFormat.HEADER)
        val salt = CloudFormat.parseHeader(header, CloudFormat.KIND_ORIGINAL)
        val key = JcaKit.objectKey(master, CloudFormat.KIND_ORIGINAL, id, salt)
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        return JcaKit.Opening(java.io.ByteArrayInputStream(bytes, start, bytes.size - start), key, header, id, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)).readBytes()
    }

    fun openMeta(idHex: String): CloudEntry {
        val id = CloudKeys.fromHex(idHex)!!
        val block = objectBytes("o/$idHex").copyOf(CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL))
        return CloudEntry.fromJson(String(CloudFormat.openMeta(master, id, block)))!!
    }

    fun openThumb(idHex: String): ByteArray = CloudSeal.open(master, CloudFormat.KIND_THUMB, CloudKeys.fromHex(idHex)!!, objectBytes("t/$idHex"))

    /** A thumbnail's object for [idHex], sealed as the writer seals it (for a test that puts one in the bucket itself). */
    fun sealThumb(idHex: String, plain: ByteArray): ByteArray = CloudSeal.seal(master, CloudFormat.KIND_THUMB, CloudKeys.fromHex(idHex)!!, plain)

    fun idOf(source: com.markfoundry.sealedbucket.domain.BackupSource): String = CloudKeys.hex(keys.id(source.key, source.sizeBytes, source.modifiedMs))

    /** Every entry of every index segment now in the bucket. */
    fun indexEntries(): List<CloudEntry> = index().readAll()

    fun segments(): List<String> = server.objects.keys.filter { it.startsWith(prefix + "x/") }.sorted()

    /** Every entry of every segment as written, not merged: an id twice is there twice. */
    fun segmentEntries(): List<CloudEntry> = segments().flatMap { key ->
        val id = CloudIndex.segmentId(key.removePrefix(prefix + "x/"))!!
        CloudEntry.parseSegment(CloudSeal.open(master, CloudFormat.KIND_INDEX, id, objectBytes(key.removePrefix(prefix))))!!.entries
    }

    /** What the journal on the phone holds now, read the way [CloudIndex] reads it (a record that does not open is passed over). Safe while another thread appends. */
    fun journalEntries(): List<CloudEntry> {
        val bytes = if (journal.isFile) journal.readBytes() else return emptyList()
        val key = keys.journal()
        val ad = "gcb1/journal/".toByteArray()
        val out = ArrayList<CloudEntry>()
        var at = 0
        while (at + 4 <= bytes.size) {
            val n = java.nio.ByteBuffer.wrap(bytes, at, 4).int
            val plain = if (n in 1..64 * 1024 && at + 4 + n <= bytes.size) {
                try {
                    Gcm.open(key, bytes.copyOfRange(at + 4, at + 4 + n), ad)
                } catch (_: java.security.GeneralSecurityException) {
                    null
                }
            } else {
                null
            }
            if (plain == null) {
                at++
                continue
            }
            CloudEntry.fromJson(String(plain, Charsets.UTF_8))?.let(out::add)
            at += 4 + n
        }
        return out
    }

    fun objectKeys(): List<String> = server.objects.keys.filter { it.startsWith(prefix + "o/") }.sorted()
}
