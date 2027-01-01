package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.cloud.engine.EngineHarnessKit
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkedObject
import com.markfoundry.sealedbucket.backup.cloud.restore.BucketReader
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreList
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreOpen
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreSession
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.File
import java.io.OutputStream
import javax.crypto.Cipher

/**
 * What a host app's debug harnesses read of the format that is not its API: internal members, and members marked [SealedBucketInternal],
 * which a host app cannot opt in to. Test fixtures, so only a debug build holds them, never a release, and the debug code names no marker.
 */
object HarnessKit {
    /**
     * The Rust engine's probes on a device (docs/RUST_WIRING.md section 7), in this order so the first is the process's first use of the
     * library: its first use, a setup and a run to a bucket in memory under [dir], and a port that throws. Report lines only.
     */
    fun engineProbes(dir: File, log: CoreLog): List<String> =
        EngineHarnessKit.firstUse() + EngineHarnessKit.roundtrip(File(dir, "roundtrip"), log) + EngineHarnessKit.throwingPort(File(dir, "throwing"), log)

    /** A new random recovery code, for a harness that seeds a bucket of its own (a host is to get one through [SetupAttempt.newKeys]). */
    fun newCode(): CloudCode = CloudCode.generate()

    /**
     * An opened restore session over a harness's own [bucket], for `RestoreWiring.open` (a host's sessions are the package's own, [RestoreSession] has no
     * public constructor): its list names an id through [entryOf], null when the list does not name it.
     */
    fun restoreOpen(stamp: String, targetId: String, bucket: BucketReader, entryOf: (String) -> CloudEntry?, idOf: (BackupSource) -> String): RestoreOpen =
        RestoreOpen.Ready(RestoreSession(stamp, targetId, bucket, { RestoreList { entryOf(it) } }, idOf))

    /** A new random master key, for a harness that seeds a bucket of its own ([CloudRepo.newMaster]). The caller wipes it. */
    fun newMaster(): ByteArray = CloudRepo.newMaster()

    /** The bucket's `repo.json` for [code] ([CloudRepo.repoJson]). */
    fun repoJson(code: CloudCode): ByteArray = CloudRepo.repoJson(code)

    /** The key object `k`: [master] sealed under [code] ([CloudRepo.wrapMaster]). */
    fun wrapMaster(code: CloudCode, master: ByteArray): ByteArray = CloudRepo.wrapMaster(code, master)

    /** [bytes] as lower-case hex ([CloudKeys.hex]), the way the format names an object. */
    fun hex(bytes: ByteArray): String = CloudKeys.hex(bytes)

    /** The bytes of an id written as hex, or null when [text] is not one ([CloudKeys.fromHex]). */
    fun fromHex(text: String): ByteArray? = CloudKeys.fromHex(text)

    /** The ids a backup gives a library file under [master] (from its key, size and modified time, [CloudKeys.id]), as hex. */
    fun idsOf(master: ByteArray): (sourceKey: String, size: Long, modifiedMs: Long) -> String {
        val keys = CloudKeys(master)
        return { sourceKey, size, modifiedMs -> CloudKeys.hex(keys.id(sourceKey, size, modifiedMs)) }
    }

    /** The original of [entry] sealed as a run seals it ([SealingOutputStream.fresh] with its metadata line), written to [out]. */
    fun sealOriginal(out: OutputStream, master: ByteArray, entry: CloudEntry, plain: ByteArray) {
        val id = checkNotNull(CloudKeys.fromHex(entry.id)) { "an entry's id is hex" }
        SealingOutputStream.fresh(out, master, CloudFormat.KIND_ORIGINAL, id, entry.blockJson(), plain.size.toLong()).apply {
            write(plain)
            finishStream()
        }
    }

    /** The id an index segment named [nameHex] is sealed under, or null for a name that is not one ([CloudIndex.segmentId]). */
    fun segmentId(nameHex: String): ByteArray? = CloudIndex.segmentId(nameHex)

    /** The key of one object from the master key and the salt of its header ([JcaKit.objectKey]: the harness reads with a second implementation). The caller wipes it. */
    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = JcaKit.objectKey(ikm, kind, id, salt)

    /** An original as its block describes it, for a harness that reads its own copy of a bucket ([ChunkedObject] is made by the library only). */
    fun chunkedObject(idHex: String, id: ByteArray, header: ByteArray, salt: ByteArray, size: Long, block: CloudEntry): ChunkedObject =
        ChunkedObject(idHex, id, header, salt, size, block)

    /** The parts of [obj] a harness needs to open its chunks itself: the id's bytes, its header and the header's salt. */
    fun idOf(obj: ChunkedObject): ByteArray = obj.id

    fun headerOf(obj: ChunkedObject): ByteArray = obj.header

    fun saltOf(obj: ChunkedObject): ByteArray = obj.salt

    /** A whole small object (a thumbnail, a segment) sealed as the writer seals it ([CloudSeal.seal]). */
    fun seal(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray): ByteArray = CloudSeal.seal(ikm, kind, id, plain)

    /** An original's metadata block for [json] ([JcaKit.sealMeta]). */
    fun sealMeta(ikm: ByteArray, id: ByteArray, header: ByteArray, json: ByteArray): ByteArray = JcaKit.sealMeta(ikm, id, header, json)

    /** The JSON of an original's metadata block, from its header and block ([CloudFormat.openMeta]). */
    fun openMeta(ikm: ByteArray, id: ByteArray, headerAndMeta: ByteArray): ByteArray = CloudFormat.openMeta(ikm, id, headerAndMeta)

    /** [bytes] as text when they are valid UTF-8, else null ([Utf8.strict]): what the library reads a block with. */
    fun strictText(bytes: ByteArray): String? = Utf8.strict(bytes)

    /** The associated data of an object's chunks ([JcaKit.aad]). */
    fun aad(header: ByteArray, id: ByteArray): ByteArray = JcaKit.aad(header, id)

    /** Chunk [index] of an object opened with its [key] and [aad]: [size] sealed bytes of [src] from [at]; [last] for the object's last chunk. */
    fun openChunk(key: ByteArray, aad: ByteArray, index: Long, last: Boolean, src: ByteArray, at: Int, size: Int): ByteArray =
        JcaKit.gcm(Cipher.DECRYPT_MODE, key, JcaKit.nonce(index, last), aad).doFinal(src, at, size)
}
