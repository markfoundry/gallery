package com.markfoundry.gallery.convert

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem

/** What happens to the JPG after its HEIC is made: it stays, or it goes to Trash for 30 days (never deleted for good). */
enum class JpgFate { KEEP, TRASH }

/**
 * The bulk tool's skip reasons, read for ONE photo the owner chose on purpose (owner request 12-25). Where the bulk run
 * keeps a JPG out of caution, a single conversion tells the owner what would be lost and lets the owner accept it
 * ([Kind.ACCEPT]); things that are only worth saying are notes ([Kind.INFO]); what the app cannot do safely stays a
 * [Kind.BLOCK]. A reason without a row in [decide] is a block, so a rule added to [SkipReason] later is safe by default.
 */
object SingleRules {
    /** BLOCK: cannot go on. ACCEPT: goes on only after the owner ticks it. INFO: said, nothing to tick. */
    enum class Kind { BLOCK, ACCEPT, INFO }

    data class Finding(val reason: SkipReason, val kind: Kind, val text: String)

    /** Everything known about one JPG before anything is made: its row, its first and last bytes, the phone's limits. */
    class Facts(
        val item: MediaItem,
        /** Null when the file could not be opened. */
        val file: SkipRules.FileFacts?,
        val canReadLocation: Boolean,
        val pixelBudget: Long,
        val keptBackups: Set<Long>,
        /** [SkipRules.heicKey] of every HEIC in the library. */
        val heicNames: Set<String>,
    )

    /** The findings of one photo and what it takes to go on. */
    class Assessment(val findings: List<Finding>) {
        val blocks: List<Finding> get() = findings.filter { it.kind == Kind.BLOCK }
        val accepts: List<Finding> get() = findings.filter { it.kind == Kind.ACCEPT }
        val notes: List<Finding> get() = findings.filter { it.kind == Kind.INFO }

        /** No block, and every warning ticked in [accepted]. */
        fun ready(accepted: Set<SkipReason>): Boolean = blocks.isEmpty() && accepts.all { it.reason in accepted }
    }

    private val fileTimeDates = setOf(DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN)

    /** "image/jpeg" and the spelling "image/jpg" some apps write: the menu and the sheet must agree on what a JPG is. */
    fun isJpeg(mime: String): Boolean = mime.equals("image/jpeg", ignoreCase = true) || mime.equals("image/jpg", ignoreCase = true)

    /**
     * The decoder, not the file's XMP, is the truth about an Ultra HDR gain map: one the detector missed still decodes with its map,
     * and the HEIC keeps the base picture only. [found] at decode, [required]: this is the real run (the estimate shows it instead);
     * the photo then stays unless the owner ticked the Ultra HDR warning.
     */
    fun gainMapVerdict(found: Boolean, required: Boolean, accepted: Set<SkipReason>): SkipReason? =
        if (found && required && SkipReason.ULTRA_HDR !in accepted) SkipReason.ULTRA_HDR else null

    /** Warnings that start ticked: the bulk tool's "Trim odd-size photos" is on by default, and a pixel row is a small loss. */
    val DEFAULT_ACCEPTED: Set<SkipReason> = setOf(SkipReason.ODD_SIZE)

    /** What [reason] means for one chosen photo, or null when it does not apply (the week rule, the editor's own names). */
    fun decide(reason: SkipReason, fate: JpgFate): Finding? {
        fun block(text: String) = Finding(reason, Kind.BLOCK, text)
        fun accept(keep: String, trash: String) = Finding(reason, Kind.ACCEPT, if (fate == JpgFate.KEEP) keep else trash)
        fun note(text: String) = Finding(reason, Kind.INFO, text)
        return when (reason) {
            SkipReason.TOO_RECENT, SkipReason.MADE_BY_EDITOR -> null
            SkipReason.UNDO_PENDING ->
                if (fate == JpgFate.TRASH) block("You replaced this photo in the editor within the hour. Its Undo still needs the JPG, so it can't go to Trash yet.") else null
            SkipReason.MOTION_PHOTO -> accept(
                "It is converted as a still: the moving part is not in the HEIC. The JPG keeps it.",
                "It is converted as a still: the moving part is lost when the JPG leaves Trash.",
            )
            SkipReason.ULTRA_HDR -> accept(
                "The extra HDR brightness is not in the HEIC. The JPG keeps it.",
                "The extra HDR brightness is lost when the JPG leaves Trash.",
            )
            SkipReason.EXTRA_IMAGES -> accept(
                "The depth map and other extra images inside are dropped from the HEIC. The JPG keeps them.",
                "The depth map and other extra images inside are lost when the JPG leaves Trash.",
            )
            SkipReason.PORTRAIT -> accept(
                "Samsung Gallery can no longer change the blur on the HEIC. The JPG keeps it.",
                "Samsung Gallery can no longer change the blur once the JPG leaves Trash.",
            )
            SkipReason.VIVID_COLOURS -> accept(
                "The most vivid colours are toned down in the HEIC. The JPG keeps them.",
                "The most vivid colours are toned down for good when the JPG leaves Trash.",
            )
            SkipReason.ODD_SIZE -> accept(
                "The width or height is an odd number, so the HEIC loses one pixel row or column. The JPG keeps it.",
                "The width or height is an odd number, so one pixel row or column is lost when the JPG leaves Trash.",
            )
            SkipReason.ALREADY_SMALL -> note("This file is already small, so the HEIC may barely be smaller.")
            SkipReason.NO_OWN_DATE -> note("This photo has no date of its own, so the new file keeps the old file's date.")
            SkipReason.NOT_JPEG -> block("Only JPGs can be converted to HEIC.")
            SkipReason.TOO_LARGE -> block("This photo has too many pixels to convert in this phone's memory.")
            SkipReason.HEIC_EXISTS -> block("A HEIC with this name is already in the folder.")
            SkipReason.UNUSUAL_JPEG -> block("This kind of JPG (CMYK, 12-bit or another rare one) stays as it is.")
            SkipReason.SAMSUNG_EDITS -> block("Samsung Gallery's edit history can't be carried over, so Samsung Gallery could no longer undo its edits.")
            SkipReason.OTHER_SAMSUNG_DATA -> block("It carries Samsung camera data this app can't read, so nothing is risked.")
            SkipReason.EXTRA_DATA -> block("There is data after the picture that a HEIC couldn't carry.")
            SkipReason.LOCATION_HIDDEN -> block("Allow Photos to read photo locations first, or the HEIC would lose where this was taken.")
            SkipReason.DAMAGED_DETAILS -> block("Its EXIF can't be read, so it couldn't be copied.")
            SkipReason.UNREADABLE -> block("The file is damaged or incomplete.")
            SkipReason.FAILED_CHECK -> block("The HEIC wasn't close enough to the JPG, so the JPG stays.")
            SkipReason.TOO_LITTLE_GAIN -> block("This photo would not get smaller, so it stays a JPG.")
            SkipReason.NOT_SAVED -> block("Android didn't take the HEIC (storage or folder), so the JPG stays.")
            SkipReason.DATA_NOT_MOVED -> block("Its tags couldn't be moved to the HEIC, so the JPG stays.")
            // Also what a reason added to SkipReason later means here until it gets a row of its own: a block.
            else -> block(reason.why)
        }
    }

    /** Every finding for [f], blocks first, then warnings, then notes (each in the order of [SkipReason]). */
    fun findings(f: Facts, fate: JpgFate): List<Finding> {
        val found = ArrayList<SkipReason>()
        val item = f.item
        if (item.isVideo || !isJpeg(item.mime)) return listOfNotNull(decide(SkipReason.NOT_JPEG, fate))
        val pixels = item.width.toLong() * item.height
        if (item.width % 2 != 0 || item.height % 2 != 0) found += SkipReason.ODD_SIZE
        if (pixels > f.pixelBudget || item.width > SkipRules.MAX_SIDE || item.height > SkipRules.MAX_SIDE) found += SkipReason.TOO_LARGE
        if (item.sizeBytes < SkipRules.SMALL_BYTES || (pixels > 0 && item.sizeBytes < SkipRules.SMALL_BYTES_PER_PIXEL * pixels)) found += SkipReason.ALREADY_SMALL
        if (item.dateSource in fileTimeDates) found += SkipReason.NO_OWN_DATE
        if (item.id in f.keptBackups) found += SkipReason.UNDO_PENDING
        if (SkipRules.heicKey(item.relativePath, item.name) in f.heicNames) found += SkipReason.HEIC_EXISTS
        found += fileReasons(f.file, f.canReadLocation)
        return found.distinct().mapNotNull { decide(it, fate) }.sortedWith(compareBy({ it.kind.ordinal }, { it.reason.ordinal }))
    }

    private fun fileReasons(file: SkipRules.FileFacts?, canReadLocation: Boolean): List<SkipReason> {
        val info = file?.info
        if (file == null || info == null || info.frame == null) return listOf(SkipReason.UNREADABLE)
        val out = ArrayList<SkipReason>()
        val samsung = file.trailer?.let(SamsungTrailer::kindOf)
        if (file.features.motionPhoto || samsung == SamsungTrailer.Kind.MOTION) out += SkipReason.MOTION_PHOTO
        if (file.features.ultraHdr) out += SkipReason.ULTRA_HDR
        // As the bulk tool reads it: an Ultra HDR file's one big picture is its gain map, not an extra image.
        if (info.mpfSecondarySizes.any { it > SkipRules.MPF_EXTRA_LIMIT } && (!file.features.ultraHdr || info.mpfSecondarySizes.size > 1)) out += SkipReason.EXTRA_IMAGES
        if (!info.trusted) out += SkipReason.UNUSUAL_JPEG
        when (samsung) {
            SamsungTrailer.Kind.EDIT_HISTORY -> out += SkipReason.SAMSUNG_EDITS
            SamsungTrailer.Kind.OTHER -> out += SkipReason.OTHER_SAMSUNG_DATA
            SamsungTrailer.Kind.PORTRAIT -> out += SkipReason.PORTRAIT
            else -> Unit
        }
        if (file.hasExifBlock && file.exif == null) out += SkipReason.DAMAGED_DETAILS
        if (!canReadLocation && file.exif?.hasGps == true) out += SkipReason.LOCATION_HIDDEN
        return out
    }

    fun assess(f: Facts, fate: JpgFate): Assessment = Assessment(findings(f, fate))

    /**
     * The moving part of a Motion Photo is what the owner already accepted to lose: the check that every trailing byte is
     * explained ([SkipRules.trailing]) then must not block it. A gain map and extra images are explained by the
     * multi-picture index instead ([SkipRules.mpfBytes]), so a file with more bytes than that still stays.
     */
    fun explainsTrailingData(accepted: Set<SkipReason>): Boolean = SkipReason.MOTION_PHOTO in accepted
}
