package com.markfoundry.gallery.data.drive

/** What a file or folder on a drive is, for the browser. Everything that is not a folder, photo or video is [OTHER]. */
enum class DriveKind { FOLDER, PHOTO, VIDEO, OTHER }

/** One folder, photo or video of a drive, as its provider listed it. [sizeBytes] -1 and [modifiedMs] 0: not known. */
data class DriveEntry(
    val docId: String,
    val name: String,
    val mime: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val kind: DriveKind,
    /** The provider says it makes thumbnails of its own for this file (FLAG_SUPPORTS_THUMBNAIL). */
    val providesThumbnail: Boolean = false,
) {
    val isMedia: Boolean get() = kind == DriveKind.PHOTO || kind == DriveKind.VIDEO
    val isVideo: Boolean get() = kind == DriveKind.VIDEO
}

/** The listing of one folder: folders first, then photos and videos, each in natural name order. */
data class DriveFolder(val entries: List<DriveEntry>, val otherFiles: Int) {
    val folders: List<DriveEntry> get() = entries.filter { it.kind == DriveKind.FOLDER }
    val media: List<DriveEntry> get() = entries.filter { it.isMedia }
    val isEmpty: Boolean get() = entries.isEmpty() && otherFiles == 0
}

/** Why a drive cannot be browsed. Both are designed states, never a crash. */
enum class DriveProblem {
    /** Unplugged, the card is out, or the provider is not answering. */
    NOT_CONNECTED,

    /** The system no longer lets Photos read it (the grant was taken back). */
    NO_ACCESS,
}

sealed interface DriveListing {
    data class Ok(val folder: DriveFolder) : DriveListing
    data class Problem(val problem: DriveProblem) : DriveListing
}
