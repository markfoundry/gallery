package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import java.security.MessageDigest

/** Entries and segments for the library's index tests: made as a backup run makes them, or damaged on purpose. Plain values, no bucket (the jdk fixtures' `LibraryBucket` puts them in one). */
object LibraryKit {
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
}
