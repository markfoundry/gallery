package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudIndex
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.CloudSeal
import com.markfoundry.gallery.net.FakeS3Server.Stored
import java.security.MessageDigest

/** Entries, segments and objects for the library's index tests: made as a backup run makes them, or damaged on purpose. */
internal object LibraryKit {
    private const val DIGITS = "0123456789abcdef"

    /** The SHA-256 of [text] as 64 lower-case hex characters (a table, not a format call: a hundred thousand entries make two each). */
    fun sha(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        val out = CharArray(2 * digest.size)
        for ((i, b) in digest.withIndex()) {
            out[2 * i] = DIGITS[(b.toInt() and 0xFF) ushr 4]
            out[2 * i + 1] = DIGITS[b.toInt() and 15]
        }
        return String(out)
    }

    /** The id of the file number [n]: 64 lower-case hex characters. */
    fun id(n: Int): String = sha("id$n")

    /** A segment's name: 32 lower-case hex characters, in the order of [n]. */
    fun name(n: Int): String = "%032x".format(n)

    fun entry(
        n: Int,
        name: String = "IMG_$n.jpg",
        folder: String = "DCIM/Camera/",
        taken: Long = 1_700_000_000_000L + n * 1000L,
        size: Long = 1000L + n,
        mod: Long = 1_700_000_000_000L + n,
        at: Long = n.toLong(),
        mime: String = "image/jpeg",
        sha: String? = sha("h$n"),
        thumbnail: Boolean = true,
        isPrivate: Boolean = false,
        rebuilt: Boolean = false,
        id: String = id(n),
        width: Int = 4000,
        height: Int = 3000,
    ) = CloudEntry(id, name, folder, mime, size, mod, taken, width, height, isPrivate, sha, thumbnail, at, rebuilt)

    /** A segment's plaintext: its first line, then [entries] and any [extraLines] (as they are, damaged or not). */
    fun plain(seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList(), extraLines: List<String> = emptyList()): ByteArray =
        (CloudEntry.segment(seq, entries, replaces).toString(Charsets.UTF_8) + extraLines.joinToString("") { "\n$it" }).toByteArray(Charsets.UTF_8)

    /** What the bucket holds for the segment called [name]: [plain] sealed as the writer seals it, for that name. */
    fun sealed(rig: CloudRig, name: String, plain: ByteArray): ByteArray = CloudSeal.seal(rig.master, CloudFormat.KIND_INDEX, CloudIndex.segmentId(name)!!, plain)

    /** Puts the segment [name] in the bucket (straight into the fake server: not a request). Returns its sealed bytes. */
    fun put(rig: CloudRig, name: String, plain: ByteArray): ByteArray = sealed(rig, name, plain).also { rig.server.objects[rig.prefix + "x/" + name] = Stored(it, emptyMap()) }

    fun put(rig: CloudRig, name: String, seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList()): ByteArray = put(rig, name, plain(seq, entries, replaces))

    fun remove(rig: CloudRig, name: String) {
        rig.server.objects.remove(rig.prefix + "x/" + name)
    }

    fun bytesOf(rig: CloudRig, name: String): ByteArray = rig.server.objects.getValue(rig.prefix + "x/" + name).bytes

    /** Every segment object of the bucket: the name and its bytes. */
    fun segments(rig: CloudRig): Map<String, ByteArray> = rig.server.objects.filterKeys { it.startsWith(rig.prefix + "x/") }.entries.associate { it.key.removePrefix(rig.prefix + "x/") to it.value.bytes }

    fun clearSegments(rig: CloudRig) {
        rig.server.objects.keys.removeIf { it.startsWith(rig.prefix + "x/") }
    }

    /** The requests that wrote, hid or deleted anything. */
    fun writes(rig: CloudRig) = rig.server.requests.filter { it.method == "PUT" || it.method == "POST" || it.method == "DELETE" }

    /** The listing requests of `x/` and the reads of one segment. */
    fun lists(rig: CloudRig) = rig.server.requests.filter { it.method == "GET" && it.key.isEmpty() && it.param("list-type") == "2" }

    fun segmentGets(rig: CloudRig) = rig.server.requests("GET", "x/")
}
