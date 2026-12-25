package com.markfoundry.gallery.convert

import java.util.Locale

/** File names of the single-photo tools. */
object SingleNames {
    private val compressedSuffix = Regex("""_compressed\d*$""", RegexOption.IGNORE_CASE)

    /** `IMG_1.jpg` becomes `IMG_1.heic` (what [HeicLibrary.publish] names it). */
    fun heic(jpgName: String): String = jpgName.substringBeforeLast('.') + ".heic"

    /** A HEIC of this name already sits in that folder ([SkipRules.heicKey] of every HEIC in the library). */
    fun heicTaken(path: String, jpgName: String, heicKeys: Set<String>): Boolean = SkipRules.heicKey(path, jpgName) in heicKeys

    /**
     * `IMG_1_compressed.jpg`, then `_compressed2`, `_compressed3` ... the first not in [taken] (case-insensitive).
     * Compressing a compressed copy continues its number instead of stacking suffixes. The extension is the format's
     * ([ext] when given, else `jpg` or `webp`, and a resize-only file keeps its own).
     */
    fun compressed(original: String, kind: CompressKind, taken: Collection<String>, ext: String? = null): String {
        val used = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val dot = original.lastIndexOf('.')
        val stem = (if (dot > 0) original.substring(0, dot) else if (dot == 0) "" else original).replace(compressedSuffix, "").ifEmpty { "photo" }
        val extension = ext ?: when (kind) {
            CompressKind.JPEG -> "jpg"
            CompressKind.WEBP_LOSSY -> "webp"
            CompressKind.RESIZE_ONLY -> if (dot > 0 && dot < original.lastIndex) original.substring(dot + 1).lowercase(Locale.ROOT) else "png"
        }
        var n = 1
        while (true) {
            val name = if (n == 1) "${stem}_compressed.$extension" else "${stem}_compressed$n.$extension"
            if (name.lowercase(Locale.ROOT) !in used) return name
            n++
        }
    }
}
