package com.markfoundry.gallery.domain

import java.util.Locale

/** What a file holds, as the app treats it: photos and videos go in the library; audio is only recognised, so it stays out of it. */
enum class FormatKind { IMAGE, VIDEO, AUDIO }

/**
 * One file format the app knows (docs/FORMATS.md has the same table with what was checked on which Android).
 *
 * [decodeSince]: the Android API level from which the platform is expected to decode it (images: ImageDecoder and
 * BitmapFactory; videos and audio: a media3 extractor exists for the container, the codec inside still depends on the
 * phone), [ALWAYS] when every supported Android does, null when no Android version is known to. The app still tries a
 * format whose decoder is unknown and shows the graceful "can't show this here" state when the try fails.
 */
data class FileFormat(
    /** "HEIC", "JPEG", "MP3": what people call it. */
    val name: String,
    val kind: FormatKind,
    /** MIME types, lower case; the first is the one the app writes. */
    val mimes: List<String>,
    /** File extensions, lower case without the dot; the first is the usual one. */
    val extensions: List<String>,
    val decodeSince: Int?,
    /** The container can hold an animation (GIF, WebP, APNG, AVIF and HEIF sequences). */
    val mayAnimate: Boolean = false,
    /** From this API level the platform plays the animation (AnimatedImageDrawable); null when not known to. */
    val animatesSince: Int? = null,
    /** The app can write a file in this format (Bitmap.compress). */
    val canEncode: Boolean = false,
    /** androidx ExifInterface 1.4.2 can save EXIF into it (isSupportedFormatForSavingAttributes: JPEG, PNG, WebP). */
    val canWriteExif: Boolean = false,
    /** BitmapRegionDecoder reads it: the viewer can decode sharp tiles when zoomed in. */
    val regionDecode: Boolean = false,
    /** A camera RAW file: what Android shows is the platform's RAW decode or the embedded preview. */
    val raw: Boolean = false,
)

/**
 * Which formats the app can show, play, edit and save, in one table. Pure Kotlin: Android's API level is passed in
 * (`Build.VERSION.SDK_INT`), so every answer is testable on the JVM. The viewer, the info sheet, the library query's
 * extension fallback and the editor's Save choices all ask here.
 */
object FormatSupport {
    /** Decoded on every Android the app runs on (minSdk 30). */
    const val ALWAYS = 1

    private const val P = 28 // ImageDecoder, AnimatedImageDrawable, HEIF
    private const val S = 31 // AVIF

    val JPEG = FileFormat("JPEG", FormatKind.IMAGE, listOf("image/jpeg", "image/jpg", "image/pjpeg"), listOf("jpg", "jpeg", "jpe", "jfif"), ALWAYS, canEncode = true, canWriteExif = true, regionDecode = true)
    val PNG = FileFormat("PNG", FormatKind.IMAGE, listOf("image/png", "image/apng"), listOf("png", "apng"), ALWAYS, mayAnimate = true, canEncode = true, canWriteExif = true, regionDecode = true)
    val WEBP = FileFormat("WebP", FormatKind.IMAGE, listOf("image/webp"), listOf("webp"), ALWAYS, mayAnimate = true, animatesSince = P, canEncode = true, canWriteExif = true, regionDecode = true)
    val GIF = FileFormat("GIF", FormatKind.IMAGE, listOf("image/gif"), listOf("gif"), ALWAYS, mayAnimate = true, animatesSince = P)
    val HEIC = FileFormat("HEIC", FormatKind.IMAGE, listOf("image/heic", "image/heic-sequence"), listOf("heic", "heics"), P, mayAnimate = true, regionDecode = true)
    val HEIF = FileFormat("HEIF", FormatKind.IMAGE, listOf("image/heif", "image/heif-sequence"), listOf("heif", "hif", "heifs"), P, mayAnimate = true, regionDecode = true)
    val AVIF = FileFormat("AVIF", FormatKind.IMAGE, listOf("image/avif", "image/avif-sequence"), listOf("avif", "avifs"), S, mayAnimate = true)
    val BMP = FileFormat("BMP", FormatKind.IMAGE, listOf("image/bmp", "image/x-ms-bmp", "image/x-bmp"), listOf("bmp", "dib"), ALWAYS)
    val ICO = FileFormat("ICO", FormatKind.IMAGE, listOf("image/x-icon", "image/vnd.microsoft.icon", "image/ico"), listOf("ico", "cur"), ALWAYS)
    val WBMP = FileFormat("WBMP", FormatKind.IMAGE, listOf("image/vnd.wap.wbmp"), listOf("wbmp"), ALWAYS)
    val JXL = FileFormat("JPEG XL", FormatKind.IMAGE, listOf("image/jxl"), listOf("jxl"), null, mayAnimate = true)
    val TIFF = FileFormat("TIFF", FormatKind.IMAGE, listOf("image/tiff", "image/tif"), listOf("tif", "tiff"), null)
    val SVG = FileFormat("SVG", FormatKind.IMAGE, listOf("image/svg+xml"), listOf("svg", "svgz"), null)
    val PSD = FileFormat("PSD", FormatKind.IMAGE, listOf("image/vnd.adobe.photoshop", "image/x-photoshop"), listOf("psd"), null)
    val DNG = FileFormat("DNG", FormatKind.IMAGE, listOf("image/x-adobe-dng", "image/dng"), listOf("dng"), ALWAYS, raw = true)

    /** Camera RAW files other than DNG: Android decodes them through Skia's RAW codec (the embedded preview). */
    val RAWS = listOf(
        raw("CR2", "image/x-canon-cr2", "cr2"), raw("CR3", "image/x-canon-cr3", "cr3"), raw("NEF", "image/x-nikon-nef", "nef"),
        raw("NRW", "image/x-nikon-nrw", "nrw"), raw("ARW", "image/x-sony-arw", "arw"), raw("RW2", "image/x-panasonic-rw2", "rw2"),
        raw("ORF", "image/x-olympus-orf", "orf"), raw("PEF", "image/x-pentax-pef", "pef"), raw("SRW", "image/x-samsung-srw", "srw"),
        raw("RAF", "image/x-fuji-raf", "raf"),
    )

    // Videos: media3 has an extractor for each container below; the codec inside depends on the phone's decoders.
    val MP4 = FileFormat("MP4", FormatKind.VIDEO, listOf("video/mp4"), listOf("mp4"), ALWAYS)
    val M4V = FileFormat("M4V", FormatKind.VIDEO, listOf("video/x-m4v"), listOf("m4v"), ALWAYS)
    val MOV = FileFormat("MOV", FormatKind.VIDEO, listOf("video/quicktime"), listOf("mov", "qt"), ALWAYS)
    val GP3 = FileFormat("3GP", FormatKind.VIDEO, listOf("video/3gpp", "video/3gpp2", "video/3gp"), listOf("3gp", "3gpp", "3g2"), ALWAYS)
    val MKV = FileFormat("MKV", FormatKind.VIDEO, listOf("video/x-matroska", "video/mkv"), listOf("mkv"), ALWAYS)
    val WEBM = FileFormat("WebM", FormatKind.VIDEO, listOf("video/webm"), listOf("webm"), ALWAYS)
    val TS = FileFormat("MPEG-TS", FormatKind.VIDEO, listOf("video/mp2t", "video/mp2ts", "video/vnd.dlna.mpeg-tts"), listOf("ts", "m2ts", "mts"), ALWAYS)
    val AVI = FileFormat("AVI", FormatKind.VIDEO, listOf("video/avi", "video/x-msvideo", "video/msvideo"), listOf("avi"), ALWAYS)
    val FLV = FileFormat("FLV", FormatKind.VIDEO, listOf("video/x-flv"), listOf("flv"), ALWAYS)
    val MPG = FileFormat("MPEG", FormatKind.VIDEO, listOf("video/mpeg", "video/mp2p"), listOf("mpg", "mpeg", "vob"), ALWAYS)
    val WMV = FileFormat("WMV", FormatKind.VIDEO, listOf("video/x-ms-wmv", "video/x-ms-asf"), listOf("wmv", "asf"), null)

    // Audio: never shown or played. Known by name so an audio file is not taken for a photo or a video (the library query, the header sniffer).
    val MP3 = FileFormat("MP3", FormatKind.AUDIO, listOf("audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg"), listOf("mp3"), ALWAYS)
    val M4A = FileFormat("M4A", FormatKind.AUDIO, listOf("audio/mp4", "audio/x-m4a", "audio/m4a", "audio/mp4a-latm"), listOf("m4a", "m4b", "mp4a"), ALWAYS)
    val AAC = FileFormat("AAC", FormatKind.AUDIO, listOf("audio/aac", "audio/aac-adts", "audio/x-aac"), listOf("aac", "adts"), ALWAYS)
    val FLAC = FileFormat("FLAC", FormatKind.AUDIO, listOf("audio/flac", "audio/x-flac"), listOf("flac"), ALWAYS)
    val WAV = FileFormat("WAV", FormatKind.AUDIO, listOf("audio/wav", "audio/x-wav", "audio/vnd.wave", "audio/wave"), listOf("wav"), ALWAYS)
    val OGG = FileFormat("Ogg", FormatKind.AUDIO, listOf("audio/ogg", "application/ogg", "audio/vorbis", "audio/x-ogg"), listOf("ogg", "oga"), ALWAYS)
    val OPUS = FileFormat("Opus", FormatKind.AUDIO, listOf("audio/opus"), listOf("opus"), ALWAYS)
    val AMR = FileFormat("AMR", FormatKind.AUDIO, listOf("audio/amr", "audio/amr-wb", "audio/3gpp"), listOf("amr", "awb"), ALWAYS)
    val MIDI = FileFormat("MIDI", FormatKind.AUDIO, listOf("audio/midi", "audio/x-midi", "audio/sp-midi"), listOf("mid", "midi"), null)
    val WMA = FileFormat("WMA", FormatKind.AUDIO, listOf("audio/x-ms-wma"), listOf("wma"), null)

    val formats: List<FileFormat> = listOf(JPEG, PNG, WEBP, GIF, HEIC, HEIF, AVIF, BMP, ICO, WBMP, JXL, TIFF, SVG, PSD, DNG) + RAWS +
        listOf(MP4, M4V, MOV, GP3, MKV, WEBM, TS, AVI, FLV, MPG, WMV) +
        listOf(MP3, M4A, AAC, FLAC, WAV, OGG, OPUS, AMR, MIDI, WMA)

    private val byMime: Map<String, FileFormat> = buildMap { for (f in formats) for (m in f.mimes) putIfAbsent(m, f) }
    private val byExt: Map<String, FileFormat> = buildMap { for (f in formats) for (e in f.extensions) putIfAbsent(e, f) }

    /** What "Save as copy" may write: the formats the app encodes itself. */
    val copyTargets: List<FileFormat> = listOf(JPEG, PNG, WEBP)

    /** "image/HEIC; foo" -> "image/heic". */
    fun normalize(mime: String?): String = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()

    /** "IMG.HEIC" -> "heic"; "" when there is none. */
    fun extension(name: String?): String {
        val n = name?.trim().orEmpty()
        val dot = n.lastIndexOf('.')
        return if (dot <= 0 || dot == n.lastIndex) "" else n.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun byMime(mime: String?): FileFormat? = byMime[normalize(mime)]

    fun byExtension(name: String?): FileFormat? = byExt[extension(name)]

    /**
     * A MIME type that says nothing about the content: absent, the generic binary type, or a wildcard. Then the file
     * name decides ([mimeOf]).
     */
    fun isVague(mime: String?): Boolean {
        val m = normalize(mime)
        return m.isEmpty() || m == "application/octet-stream" || m == "*/*" || m.endsWith("/*") || '/' !in m
    }

    /** The file's format: its MIME type when the app knows it, else its extension. */
    fun of(mime: String?, name: String? = null): FileFormat? = byMime(mime) ?: byExtension(name)

    /**
     * The MIME type to use for a file: [mime] as given unless it is vague ([isVague]), then the one its extension
     * implies, else [mime] as given (lower case).
     */
    fun mimeOf(mime: String?, name: String?): String {
        val m = normalize(mime)
        if (!isVague(m)) return m
        return byExtension(name)?.mimes?.first() ?: m
    }

    /**
     * Photo, video or audio, from the MIME type (any `image/`, `video/`, `audio/` type), or the extension when the
     * MIME type is vague; null for anything else (documents, apps, archives, unknown).
     */
    fun kindOf(mime: String?, name: String?): FormatKind? {
        val m = mimeOf(mime, name)
        return when {
            m.startsWith("image/") -> FormatKind.IMAGE
            m.startsWith("video/") -> FormatKind.VIDEO
            m.startsWith("audio/") || m == "application/ogg" -> FormatKind.AUDIO
            else -> null
        }
    }

    /**
     * True when the platform is expected to decode [mime]/[name] on API [sdk]; false when it is known not to, or the
     * format is unknown. An unknown or "false" format is still tried: this answer is for the docs, the editor and
     * the copy shown when a decode fails, never a reason to skip a decode.
     */
    fun canDecode(mime: String?, name: String?, sdk: Int): Boolean {
        val since = of(mime, name)?.decodeSince ?: return false
        return sdk >= since
    }

    /** The app can write this format itself (and so save an edit back into it). */
    fun canEncode(mime: String?): Boolean = byMime(mime)?.canEncode == true

    /** ExifInterface can write EXIF into this format. */
    fun canWriteExif(mime: String?): Boolean = byMime(mime)?.canWriteExif == true

    /**
     * An edit can replace the original only in a format the app both writes and keeps EXIF in (JPEG, PNG, WebP).
     * Everything else (HEIC, AVIF, GIF, RAW, BMP, TIFF, ...) is saved as a copy in one of [copyTargets].
     */
    fun canSaveBack(mime: String?): Boolean = canEncode(mime) && canWriteExif(mime)

    /** The container can hold an animation; whether this file does is in its header ([FormatSniffer]). */
    fun mayAnimate(mime: String?, name: String? = null): Boolean = of(mime, name)?.mayAnimate == true

    /** The platform is known to animate this format on API [sdk] (it may also animate others: try [mayAnimate] ones). */
    fun animates(mime: String?, name: String?, sdk: Int): Boolean = of(mime, name)?.animatesSince?.let { sdk >= it } == true

    /** BitmapRegionDecoder reads it (zoomed-in sharp tiles). */
    fun regionDecodes(mime: String?): Boolean = byMime(mime)?.regionDecode == true

    /**
     * The format name for the info sheet: "HEIC", "GIF (animated)", "MKV". [animated] is what the file's header said
     * (null when unknown). Unknown formats show their MIME subtype ("X-FOO" -> "FOO") or extension, never nothing:
     * "" only when there is neither.
     */
    fun label(mime: String?, name: String?, animated: Boolean? = null): String {
        val f = of(mime, name)
        val subtype = if (isVague(mime)) "" else normalize(mime).substringAfter('/', "").removePrefix("x-").uppercase(Locale.ROOT)
        val base = f?.name ?: subtype.ifEmpty { extension(name).uppercase(Locale.ROOT) }
        return if (animated == true && base.isNotEmpty()) "$base (animated)" else base
    }

    /**
     * The extension when it names another format than the MIME type ("PNG" content called "photo.jpg"): ".jpg", else
     * null. Both must be known to the table; an unknown extension is not a disagreement.
     */
    fun mismatchedExtension(mime: String?, name: String?): String? {
        val byType = byMime(mime) ?: return null
        val byName = byExtension(name) ?: return null
        return if (byType != byName) ".${extension(name)}" else null
    }

    private fun raw(name: String, mime: String, ext: String) =
        FileFormat(name, FormatKind.IMAGE, listOf(mime), listOf(ext), ALWAYS, raw = true)
}
