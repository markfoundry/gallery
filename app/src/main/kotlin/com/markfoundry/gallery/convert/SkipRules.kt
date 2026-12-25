package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.edit.MediaFeatures

/**
 * Why a JPG keeps its JPG (docs/HEIC-CONVERT-PLAN.md, d). [one] and [many] name the photos in a count ("14 Motion
 * Photos"); [why] is the line the reasons list shows under it.
 */
enum class SkipReason(val one: String, val many: String, val why: String) {
    NOT_JPEG("photo that isn't a JPG", "photos that aren't JPGs", "Only JPGs are converted."),
    ODD_SIZE("photo with an odd size", "photos with an odd size", "Their width or height is an odd number of pixels, which the HEIC encoder can't take."),
    TOO_LARGE("photo too large", "photos too large", "Too many pixels to convert in this phone's memory."),
    ALREADY_SMALL("already small", "already small", "Already small files would barely shrink and lose detail twice."),
    TOO_RECENT("from the last 7 days", "from the last 7 days", "You chose only photos older than 7 days."),
    NO_OWN_DATE("photo dated by its file", "photos dated by their file", "They have no date of their own (from the camera or the file name), so a new file would show today's date."),
    UNDO_PENDING("just edited", "just edited", "You replaced these in the editor within the hour; Undo still needs the JPG."),
    MADE_BY_EDITOR("saved by the editor", "saved by the editor", "Copies and originals the editor saved stay exactly as they are."),
    HEIC_EXISTS("already has a HEIC", "already have a HEIC", "A HEIC with the same name is already in the folder."),
    MOTION_PHOTO("Motion Photo", "Motion Photos", "The moving part would be lost."),
    ULTRA_HDR("Ultra HDR photo", "Ultra HDR photos", "The extra brightness (HDR) would be lost."),
    EXTRA_IMAGES("photo with extra images inside", "photos with extra images inside", "They hold more than one picture (a depth map or a second shot)."),
    UNUSUAL_JPEG("unusual JPG", "unusual JPGs", "CMYK, 12-bit or other rare JPG kinds stay as they are."),
    PORTRAIT("Portrait", "Portraits", "Include portraits is off."),
    SAMSUNG_EDITS("photo with Samsung edit history", "photos with Samsung edit history", "Samsung Gallery could no longer undo its edits."),
    OTHER_SAMSUNG_DATA("photo with other Samsung data", "photos with other Samsung data", "They carry Samsung camera data this app can't read, so nothing is risked."),
    EXTRA_DATA("photo with extra data", "photos with extra data", "There is data after the picture that a HEIC couldn't carry."),
    VIVID_COLOURS("photo with vivid colours", "photos with vivid colours", "Their colours go beyond what the HEIC here can hold."),
    LOCATION_HIDDEN("photo with a hidden location", "photos with a hidden location", "Photo location access is off, so the HEIC would lose where they were taken."),
    DAMAGED_DETAILS("photo with damaged details", "photos with damaged details", "Their EXIF can't be read, so it couldn't be copied."),
    UNREADABLE("photo that can't be read", "photos that can't be read", "The file is damaged or incomplete."),
    FAILED_CHECK("photo that didn't pass the check", "photos that didn't pass the check", "The HEIC wasn't close enough to the JPG, so the JPG stayed."),
    TOO_LITTLE_GAIN("would barely shrink", "would barely shrink", "The HEIC would be less than 10 % smaller, so the JPG stayed."),
    NOT_SAVED("photo that couldn't be saved", "photos that couldn't be saved", "Android didn't take the HEIC (storage or folder), so the JPG stayed."),
    GONE("photo no longer there", "photos no longer there", "They were moved or deleted before their turn.");

    /** The heading in the reasons list: "Motion Photos", "Already small". */
    val title: String get() = many.replaceFirstChar { it.uppercase() }

    fun count(n: Int): String = "$n ${if (n == 1) one else many}"

    /** Failures at run time (the photo was tried) rather than rules checked before. */
    val failure: Boolean get() = this == FAILED_CHECK || this == NOT_SAVED || this == UNREADABLE
}

/** What the quick rules need besides the row: options, the pixel budget and what the library already holds. */
data class QuickContext(
    val nowMs: Long,
    val onlyOlderThanWeek: Boolean,
    val pixelBudget: Long,
    val keptBackups: Set<Long>,
    /** [SkipRules.heicKey] of every HEIC in the library. */
    val heicNames: Set<String>,
)

object SkipRules {
    const val MAX_SIDE = 16_384
    const val SMALL_BYTES = 100_000L
    const val SMALL_BYTES_PER_PIXEL = 0.1
    const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    const val MPF_EXTRA_LIMIT = 64_000L

    /** Bytes after the picture that need no explaining (padding some cameras add). */
    const val TRAILING_SLACK = 1024L

    private val editorNames = Regex("""_(edit\d*|original|rotated)$""", RegexOption.IGNORE_CASE)

    /** Dates read from the file's own times, which a new file cannot keep (the HEIC's would be today). */
    private val fileTimeDates = setOf(DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN)

    /** Everything the head-and-tail read found. [hasExifBlock]: an APP1 Exif segment was there (read or not). */
    data class FileFacts(
        val info: JpegStructure.Info?,
        val features: MediaFeatures,
        val trailer: SamsungTrailer.Trailer?,
        val exif: ExifBlock.Facts?,
        val hasExifBlock: Boolean,
    )

    sealed interface Verdict {
        data class Skip(val reason: SkipReason) : Verdict

        /** [portrait]: a Samsung portrait whose depth data goes (allowed by "Include portraits"). */
        data class Convert(val portrait: Boolean) : Verdict
    }

    /** "dcim/camera/|img_9": a folder and a base name, without case, so IMG_9.jpg finds IMG_9.HEIC. */
    fun heicKey(path: String, name: String): String = path.lowercase() + "|" + name.substringBeforeLast('.').lowercase()

    /** Rules that need only the library row, checked for every JPG when the screen opens. */
    fun quick(item: MediaItem, c: QuickContext): SkipReason? {
        if (item.isVideo || !item.mime.equals("image/jpeg", ignoreCase = true)) return SkipReason.NOT_JPEG
        val pixels = item.width.toLong() * item.height
        if (item.width % 2 != 0 || item.height % 2 != 0) return SkipReason.ODD_SIZE
        if (pixels > c.pixelBudget || item.width > MAX_SIDE || item.height > MAX_SIDE) return SkipReason.TOO_LARGE
        if (item.sizeBytes < SMALL_BYTES || (pixels > 0 && item.sizeBytes < SMALL_BYTES_PER_PIXEL * pixels)) return SkipReason.ALREADY_SMALL
        if (c.onlyOlderThanWeek && item.takenMs > c.nowMs - WEEK_MS) return SkipReason.TOO_RECENT
        if (item.dateSource in fileTimeDates) return SkipReason.NO_OWN_DATE
        if (item.id in c.keptBackups) return SkipReason.UNDO_PENDING
        if (editorNames.containsMatchIn(item.name.substringBeforeLast('.'))) return SkipReason.MADE_BY_EDITOR
        if (heicKey(item.relativePath, item.name) in c.heicNames) return SkipReason.HEIC_EXISTS
        return null
    }

    /** Rules on what the file holds (its first 256 KB and last 64 KB), in the order that explains it best. */
    fun fromFile(f: FileFacts, includePortraits: Boolean, canReadLocation: Boolean): Verdict {
        val info = f.info ?: return Verdict.Skip(SkipReason.UNREADABLE)
        if (info.frame == null) return Verdict.Skip(SkipReason.UNREADABLE)
        val samsung = f.trailer?.let(SamsungTrailer::kindOf)
        if (f.features.motionPhoto || samsung == SamsungTrailer.Kind.MOTION) return Verdict.Skip(SkipReason.MOTION_PHOTO)
        if (f.features.ultraHdr) return Verdict.Skip(SkipReason.ULTRA_HDR)
        if (info.mpfSecondarySizes.any { it > MPF_EXTRA_LIMIT }) return Verdict.Skip(SkipReason.EXTRA_IMAGES)
        if (!info.trusted) return Verdict.Skip(SkipReason.UNUSUAL_JPEG)
        when (samsung) {
            SamsungTrailer.Kind.EDIT_HISTORY -> return Verdict.Skip(SkipReason.SAMSUNG_EDITS)
            SamsungTrailer.Kind.OTHER -> return Verdict.Skip(SkipReason.OTHER_SAMSUNG_DATA)
            SamsungTrailer.Kind.PORTRAIT -> if (!includePortraits) return Verdict.Skip(SkipReason.PORTRAIT)
            else -> Unit
        }
        if (f.hasExifBlock && f.exif == null) return Verdict.Skip(SkipReason.DAMAGED_DETAILS)
        if (!canReadLocation && f.exif?.hasGps == true) return Verdict.Skip(SkipReason.LOCATION_HIDDEN)
        return Verdict.Convert(portrait = samsung == SamsungTrailer.Kind.PORTRAIT)
    }

    /**
     * At run time, with the whole file read: bytes after the picture's end must be the Samsung trailer the head-and-tail
     * check already judged; anything else (an unflagged video, a second image) keeps the JPG.
     */
    fun trailing(fileSize: Long, imageEnd: Long?, trailer: SamsungTrailer.Trailer?): SkipReason? {
        val end = imageEnd ?: return SkipReason.UNREADABLE
        val explainedFrom = trailer?.takeIf { it.readable }?.start ?: fileSize
        return if ((explainedFrom - end).coerceAtLeast(0) > TRAILING_SLACK) SkipReason.EXTRA_DATA else null
    }
}
