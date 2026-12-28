package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.FolderOutcome
import com.markfoundry.gallery.actions.FolderTransfer
import com.markfoundry.gallery.actions.MediaFolders
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.VirtualAlbums
import com.markfoundry.gallery.domain.mediaSummary
import com.markfoundry.gallery.domain.Trash
import java.time.ZoneId
import java.util.Locale

/** A folder made from the folder picker ("New folder"): always under Pictures/, which takes photos and videos. */
object FolderNames {
    const val BASE = "Pictures/"
    const val MAX = 60
    private const val NOT_ALLOWED = "\\/:*?\"<>|"

    fun clean(raw: String): String = raw.trim()

    /** Why [raw] cannot name a folder, or null when it can. */
    fun problem(raw: String): String? {
        val n = clean(raw)
        return when {
            n.isEmpty() -> "Give the folder a name"
            n.any { it in NOT_ALLOWED || it.isISOControl() } -> "A folder name cannot have / \\ : * ? \" < > |"
            n.startsWith(".") -> "A folder name cannot start with a dot"
            n.length > MAX -> "Keep it under $MAX characters"
            else -> null
        }
    }

    /** "Pictures/Trips/": the relative path MediaStore takes for a new folder named [raw]. */
    fun pathFor(raw: String): String = "$BASE${clean(raw)}/"
}

/** Which device folders the "Move to folder" and "Copy to folder" pickers offer (design 5.6). */
object FolderTargets {
    /**
     * Device folders, in [albums] order, that [MediaFolders.takes] the items (never the top of storage, "Other";
     * a move never Download/ or Documents/: moving photos there through MediaStore left their rows behind, see
     * `MediaActions.moveTo`): never an album of the user's own, a hidden folder, or the folder every one of [items]
     * is already in.
     */
    fun choices(albums: List<Album>, items: List<MediaItem>, move: Boolean, hidden: Set<String>): List<Album> =
        albums.filter { a ->
            !a.virtual && a.key !in hidden && MediaFolders.takes(a.path, move) && !items.all { FolderTransfer.isIn(it, a.path) }
        }

    /** True when a move had to leave Download/ or Documents/ out of [albums]. */
    fun leftOutForMove(albums: List<Album>, hidden: Set<String>): Boolean =
        albums.any { !it.virtual && it.key !in hidden && MediaFolders.anyType(it.path) }
}

/** Copy for album and folder actions (design 5.6 and 5.46). */
object AlbumText {
    fun items(n: Int): String = SizeFormat.items(n)

    /** The Library's "+" and the name dialog's title. */
    const val NEW_ALBUM = "New album"

    /** After an album was made with nothing in it yet ("+" on the Library tab): "Created Goa trip". */
    fun created(album: String): String = "Created $album"

    /** The confirm before deleting an album of the user's own; one with nothing in it just goes (the "+" on the Library tab makes those). */
    fun deleteBody(count: Int): String =
        if (count <= 0) "The album goes." else "The album goes. Its ${SizeFormat.items(count)} stay in ${AppInfo.NAME} and in their folders."

    /** "Added 3 items to Goa trip". */
    fun added(n: Int, album: String): String = "Added ${items(n)} to $album"

    /** Everything chosen was already there. */
    fun alreadyIn(album: String): String = "Already in $album"

    fun removed(n: Int, album: String): String = "Removed ${items(n)} from $album"

    /**
     * How a move or copy into [folder] went, or null when there is nothing to say (the system dialog was declined:
     * the user knows). Partial results say how far it got and why.
     */
    fun transfer(outcome: FolderOutcome, move: Boolean, folder: String): String? {
        val verb = if (move) "Moved" else "Copied"
        val done = outcome.done.size
        val asked = outcome.total - outcome.skipped
        return when {
            asked == 0 -> "Already in $folder"
            done == 0 && outcome.couldNotAsk > 0 && outcome.failed == 0 ->
                "Could not ask Android to ${if (move) "move" else "copy"} ${items(outcome.couldNotAsk)}. Try fewer at once."
            outcome.couldNotAsk > 0 -> "$verb $done of ${items(asked)} to $folder. Could not ask about the other ${outcome.couldNotAsk}. Try fewer at once."
            done == 0 && outcome.declined > 0 && outcome.failed == 0 -> null
            done == 0 && !outcome.stopped -> "Could not ${if (move) "move" else "copy"} to $folder. That folder does not take these files."
            outcome.stopped || outcome.declined > 0 -> "$verb $done of ${items(asked)} to $folder"
            outcome.failed > 0 -> "$verb $done of ${items(asked)} to $folder. ${outcome.failed} could not go there."
            else -> "$verb ${items(done)} to $folder"
        }
    }

    /** "Moving 12 of 300 to Trips". */
    fun transferring(move: Boolean, done: Int, total: Int, folder: String): String =
        "${if (move) "Moving" else "Copying"} $done of $total to $folder"

    /** The Move to Vault confirm (design 5.18): what moves, from where, and what happens to the originals. */
    fun vaultTitle(n: Int): String = "Move ${items(n)} to the Vault?"

    fun vaultBody(items: List<MediaItem>, from: String?, virtual: Boolean): String {
        val videos = items.count { it.isVideo }
        val what = mediaSummary(items.size - videos, videos).replaceFirstChar { it.uppercase() }
        val source = from?.let { " from $it" }.orEmpty()
        val leave = if (virtual) " They also leave their folders and your other albums." else ""
        return "$what$source. They are encrypted on this phone, and the originals go to Trash for ${Trash.RETENTION_DAYS} days.$leave"
    }

    /** A name for a new album: the photos' month or span ("December 2026"), made unique among the user's albums. */
    fun suggestName(items: List<MediaItem>, albums: VirtualAlbums, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val base = Albums.spanLabel(Albums.dateSpan(items), zone, locale)?.takeIf { it.length <= VirtualAlbums.MAX_NAME } ?: "New album"
        if (VirtualAlbums.nameProblem(base, albums) == null) return base
        var n = 2
        while (VirtualAlbums.nameProblem("$base $n", albums) != null) n++
        return "$base $n"
    }
}
