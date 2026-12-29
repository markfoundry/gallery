package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.backup.cloud.library.ChunkSource
import com.markfoundry.gallery.backup.cloud.library.Climbing
import com.markfoundry.gallery.backup.cloud.library.CloudOriginals
import com.markfoundry.gallery.backup.cloud.library.LibraryIndex
import org.json.JSONObject

/**
 * What tests outside this module read of the format that stays internal: the raw bytes of a code (to see them wiped), a header made
 * from a fixed salt, the keys of one object, the strict readers of an index line, a segment header and the marker, two counters of
 * the bucket target, the library index's caps and parse count, what a video's source holds, what a repository loaded, and a setup's keys. Test fixtures,
 * so a release never holds them.
 */
object CoreKit {
    /** The raw bytes behind [code]: tests check they are in use during a run and zeroed after it. */
    fun codeBytes(code: CloudCode): ByteArray = code.secret

    /**
     * A [Repository] that keeps what each of its loads of the saved file read (the master key and the code), so a test sees them wiped after every
     * result; the file is the one the public constructor reads.
     */
    fun watchedRepository(host: Host, destination: () -> Destination?, loads: MutableList<Pair<ByteArray, CloudCode>>): Repository {
        val file = CloudSecrets(java.io.File(host.keep, RepoFiles.SECRETS), host.wrap)
        return Repository(host, destination) { file.load()?.also { loads += it.master to it.code } }
    }

    /** A new random recovery code ([CloudCode.generate]; a host is to get one through [SetupAttempt.newKeys], once `generate` is marked). */
    fun newCode(): CloudCode = CloudCode.generate()

    /** The raw bytes behind [keys]' master key: tests check they are zeroed once the keys are discarded. */
    fun masterOf(keys: SetupKeys): ByteArray = keys.master

    /** Setup keys of [code] and [master] as they are (a key of zeros, a short one): what a host can never make itself. */
    fun setupKeys(code: CloudCode, master: ByteArray): SetupKeys = SetupKeys(code, master)

    /**
     * A [BucketSetup] over [host] that records what it hands out: every [SetupKeys] its attempts make or copy goes in [made], and each load of the
     * saved file in [loads] (the master key and the code), so a test sees them wiped after every result. The file is the one the public constructor reads.
     */
    fun watchedSetup(host: Host, made: MutableList<SetupKeys>, loads: MutableList<Pair<ByteArray, CloudCode>> = ArrayList()): BucketSetup {
        val file = CloudSecrets(java.io.File(host.keep, RepoFiles.SECRETS), host.wrap)
        return BucketSetup(host, { file.load()?.also { loads += it.master to it.code } }) { synchronized(made) { made += it } }
    }

    /** [RepoFiles] by the constant's name: a host that still names a destination's files itself checks them against the package's. */
    val localNames: Map<String, String> = mapOf(
        "SECRETS" to RepoFiles.SECRETS, "JOURNAL" to RepoFiles.JOURNAL, "STATE" to RepoFiles.STATE, "LIBRARY" to RepoFiles.LIBRARY,
        "RESTORE_QUEUE" to RepoFiles.RESTORE_QUEUE, "SHARES" to RepoFiles.SHARES, "SHARE_SITE" to RepoFiles.SHARE_SITE,
        "THUMBS" to RepoFiles.THUMBS, "OPEN" to RepoFiles.OPEN, "MEDIA" to RepoFiles.MEDIA, "DEVICE_KEY" to RepoFiles.DEVICE_KEY,
    )

    /** [CloudFormat.withSalt]: a header and its key from a salt the test chooses. */
    fun withSalt(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): CloudFormat.Fresh = CloudFormat.withSalt(ikm, kind, id, salt)

    /** [CloudFormat.objectKey]: the key of one object's content. */
    fun objectKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.objectKey(ikm, kind, id, salt)

    /** [CloudFormat.metaKey]: the key of one object's metadata block. */
    fun metaKey(ikm: ByteArray, kind: Int, id: ByteArray, salt: ByteArray): ByteArray = CloudFormat.metaKey(ikm, kind, id, salt)

    /** [CloudRanged.read]: bytes [start] to [endInclusive] of an original, read through [fetch]. */
    fun readRanged(keys: CloudKeys, id: ByteArray, headAndMeta: ByteArray, start: Long, endInclusive: Long, fetch: (Long, Long) -> RangedAnswer): ByteArray =
        CloudRanged.read(keys, id, headAndMeta, start, endInclusive, fetch)

    /** [CloudEntry.entryOf]: one index line read strictly. */
    fun entryOf(o: JSONObject): CloudEntry.Companion.Line = CloudEntry.entryOf(o)

    /** [CloudEntry.header]: a segment's number and the numbers it replaces, from its parsed first line. */
    fun segmentHeader(head: JSONObject): Pair<Int, List<Int>>? = CloudEntry.header(head)

    /** [CloudRepo.repoOf]: `repo.json` read strictly. */
    fun repoOf(o: JSONObject): CloudRepo.Repo? = CloudRepo.repoOf(o)

    /** [BucketBackupTarget.strays]: the objects the last check counted whose names are not the ones the format makes. */
    fun strays(target: BucketBackupTarget): BucketBackupTarget.Strays = target.strays

    /** [BucketBackupTarget.mostPartBytes]: the most the part buffers came to at once (what 13.11 bounds). */
    fun mostPartBytes(target: BucketBackupTarget): Long = target.mostPartBytes

    /** The library index's caps on a listing ([LibraryIndex.MAX_SEGMENTS] and the three after it): tests fill a bucket to each, and past it. */
    const val MAX_SEGMENTS = LibraryIndex.MAX_SEGMENTS
    const val MAX_LISTED = LibraryIndex.MAX_LISTED
    const val MAX_LIST_PAGES = LibraryIndex.MAX_LIST_PAGES
    const val MAX_TOKEN = LibraryIndex.MAX_TOKEN

    /** [LibraryIndex.segmentsParsed]: the segments [index] has parsed so far (a look-up opens each one once). */
    fun segmentsParsed(index: LibraryIndex): Int = index.segmentsParsed

    /** A [Climbing] count as a function: a number is reported only when it is higher than the last one reported. */
    fun climbing(last: Int, report: (Int) -> Unit): (Int) -> Unit = Climbing(last, report)::to

    /** A video's source ([CloudOriginals.VideoSource]) has no window in flight. */
    fun fetchIdle(video: ChunkSource): Boolean = (video as CloudOriginals.VideoSource).fetchIdle()

    /** The decrypted chunks a video's source holds in memory now, in bytes. */
    fun memoryBytes(video: ChunkSource): Long = (video as CloudOriginals.VideoSource).memoryBytes()

    /** Runs [hook] in a video's source just before it keeps a window it fetched (a test closes the video there). */
    fun beforeRemember(video: ChunkSource, hook: () -> Unit) {
        (video as CloudOriginals.VideoSource).beforeRemember = hook
    }
}
