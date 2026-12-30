package com.markfoundry.sealedbucket.domain

import java.time.Instant
import java.time.ZoneId

/**
 * How a backup arranges files at the destination (Settings > Back up photos). Stored by name.
 * [BY_DATE]: `2026/12/IMG_1.jpg`, by the date a photo was taken. [MIRROR]: the same folders as on this phone.
 */
enum class BackupArrangement(val label: String, val example: String) {
    BY_DATE("By date", "2026/12/IMG_1.jpg"),
    MIRROR("Like on this phone", "DCIM/Camera/IMG_1.jpg"),
    ;

    companion object {
        fun of(name: String?): BackupArrangement = entries.firstOrNull { it.name == name } ?: BY_DATE
    }
}

/** One file to back up, as the planner and the engine see it: nothing but plain values, so every rule is testable. */
data class BackupSource(
    /** Where it sits on this phone, relative path plus name: the ledger's key. */
    val key: String,
    val name: String,
    val relativePath: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    /** When it was taken (0: no date at all), for the folder it goes in. */
    val dateMs: Long,
    /** The library id the bytes are read through. */
    val mediaId: Long,
    val mime: String,
    /** MediaStore left the row untyped: its id is in the Files table, not Images or Video. */
    val untyped: Boolean = false,
    /** Pixels, 0 when the library does not say: kept in a cloud backup's metadata. */
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * Where a backup puts a file and what it calls it: folders by [BackupArrangement], names that every file system
 * takes, and a numbered name instead of an overwrite. Pure Kotlin.
 */
object BackupLayout {
    /**
     * The longest file name written, in UTF-8 bytes (FAT, exFAT and ext4 stop at 255 bytes, not characters; the rest is
     * room for " (1)" and the temporary suffix).
     */
    const val MAX_NAME = 200
    private const val MAX_SEGMENT = 120

    /** The folder a backup writes into, under the folder or drive the user picked. It holds a [NOMEDIA] file. */
    const val FOLDER = "Photos backup"

    /** An empty file that tells Android's media scanner to leave a folder, and the ones below it, out of the library. */
    const val NOMEDIA = ".nomedia"

    /** Added to the name while a file is being copied; a file with it is ours and may be removed. */
    const val TEMP_SUFFIX = ".photos-part"

    private val refused = Regex("""[\\/:*?"<>|\u0000-\u001f\u007f]""")

    /** The folders under the destination for [source]: [zone] decides which month a late evening photo belongs to. */
    fun folders(arrangement: BackupArrangement, source: BackupSource, zone: ZoneId = ZoneId.systemDefault()): List<String> = when (arrangement) {
        BackupArrangement.BY_DATE ->
            if (source.dateMs <= 0) {
                listOf("Undated")
            } else {
                val d = Instant.ofEpochMilli(source.dateMs).atZone(zone)
                listOf("%04d".format(d.year), "%02d".format(d.monthValue))
            }
        BackupArrangement.MIRROR -> source.relativePath.split('/').filter { it.isNotBlank() }.map(::safeSegment).ifEmpty { listOf("Other") }
    }

    /** One folder name: no separators or characters a drive refuses, never `.` or `..`, no trailing dot or space. */
    fun safeSegment(raw: String): String {
        val cleaned = refused.replace(raw, "_").trim().trimEnd('.', ' ')
        if (cleaned.isEmpty() || cleaned.all { it == '.' }) return "_"
        return cut(cleaned, MAX_SEGMENT).trimEnd('.', ' ').ifEmpty { "_" }
    }

    /** A file name a drive takes: [safeSegment]'s rules, cut to [MAX_NAME] bytes with the extension kept. */
    fun fileName(raw: String): String {
        val cleaned = refused.replace(raw, "_").trim().trimEnd('.', ' ')
        if (cleaned.isEmpty() || cleaned.all { it == '.' }) return "file"
        if (utf8Size(cleaned) <= MAX_NAME) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val ext = if (dot > 0 && utf8Size(cleaned.substring(dot)) <= 12) cleaned.substring(dot) else ""
        return cut(cleaned.substring(0, cleaned.length - ext.length), MAX_NAME - utf8Size(ext)) + ext
    }

    private fun utf8Size(s: String): Int = s.codePoints().map { if (it < 0x80) 1 else if (it < 0x800) 2 else if (it < 0x10000) 3 else 4 }.sum()

    /** [s] cut to at most [maxBytes] bytes of UTF-8, never in the middle of a character. */
    private fun cut(s: String, maxBytes: Int): String {
        var bytes = 0
        var end = 0
        while (end < s.length) {
            val cp = s.codePointAt(end)
            val size = if (cp < 0x80) 1 else if (cp < 0x800) 2 else if (cp < 0x10000) 3 else 4
            if (bytes + size > maxBytes) break
            bytes += size
            end += Character.charCount(cp)
        }
        return s.substring(0, end)
    }

    /** [name], or "name (1).ext", "name (2).ext" ... for the first one [taken] does not know. Never overwrites. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        var n = 1
        while (true) {
            val candidate = numbered(name, n)
            if (!taken(candidate)) return candidate
            n++
        }
    }

    /** "name (n).ext": the name [freeName] gives the n-th file that wanted [name]. */
    fun numbered(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        return "$base ($n)$ext"
    }

    /** The name a file has while it is copied. */
    fun tempName(name: String): String = name + TEMP_SUFFIX

    fun isTemp(name: String): Boolean = name.endsWith(TEMP_SUFFIX)

    /** "2026/12/IMG_1.jpg", as the ledger and the screens write a destination. */
    fun path(folders: List<String>, name: String): String = (folders + name).joinToString("/")
}
