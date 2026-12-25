package com.markfoundry.gallery.domain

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
)

/**
 * Where a backup puts a file and what it calls it: folders by [BackupArrangement], names that every file system
 * takes, and a numbered name instead of an overwrite. Pure Kotlin.
 */
object BackupLayout {
    /** The longest file name written (most file systems stop at 255 bytes; the rest is room for " (1)"). */
    const val MAX_NAME = 200
    private const val MAX_SEGMENT = 120

    /** Added to the name while a file is being copied; a file with it is ours and may be removed. */
    const val TEMP_SUFFIX = ".photos-part"

    private val refused = Regex("""[\\/:*?"<>|\u0000-\u001f]""")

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
        return cleaned.take(MAX_SEGMENT).trimEnd('.', ' ').ifEmpty { "_" }
    }

    /** A file name a drive takes: [safeSegment]'s rules, cut to [MAX_NAME] with the extension kept. */
    fun fileName(raw: String): String {
        val cleaned = refused.replace(raw, "_").trim().trimEnd('.', ' ')
        if (cleaned.isEmpty() || cleaned.all { it == '.' }) return "file"
        if (cleaned.length <= MAX_NAME) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val ext = if (dot > 0 && cleaned.length - dot <= 12) cleaned.substring(dot) else ""
        return cleaned.substring(0, MAX_NAME - ext.length) + ext
    }

    /** [name], or "name (1).ext", "name (2).ext" ... for the first one [taken] does not know. Never overwrites. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (!taken(candidate)) return candidate
            n++
        }
    }

    /** The name a file has while it is copied. */
    fun tempName(name: String): String = name + TEMP_SUFFIX

    fun isTemp(name: String): Boolean = name.endsWith(TEMP_SUFFIX)

    /** "2026/12/IMG_1.jpg", as the ledger and the screens write a destination. */
    fun path(folders: List<String>, name: String): String = (folders + name).joinToString("/")
}
