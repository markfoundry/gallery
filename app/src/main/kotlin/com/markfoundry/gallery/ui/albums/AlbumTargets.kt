package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.FolderOutcome
import com.markfoundry.gallery.actions.FolderTransfer
import com.markfoundry.gallery.actions.MediaFolders
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Album
import com.markfoundry.gallery.domain.AlbumPrefs
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.PrivateFolders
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

/** Which albums "Merge into another album" offers (b46). */
object MergeTargets {
    /**
     * An album a merge may take from or put into, one rule for both sides: any album of the user's own; a device folder
     * only where a move of its own files could go back ([canTake]). A folder nothing could be moved into (Music/, an old
     * WhatsApp/ at the top of storage, Movies/ holding a photo) is never emptied by a merge either (review 2, P1).
     */
    fun mergeable(album: Album): Boolean = album.virtual || canTake(album.path, album.items)

    /**
     * True when a move can put [items] into the folder at [path]: [MediaFolders.takes] (never the top of storage,
     * Download/ or Documents/), never under Android/ (other apps' folders), and only where Android takes every type:
     * photos in DCIM/ and Pictures/, videos there and in Movies/.
     */
    private fun canTake(path: String, items: List<MediaItem>): Boolean {
        val top = path.trim('/').substringBefore('/').lowercase()
        return MediaFolders.takes(path, move = true) && top != ANDROID &&
            (items.all { it.isVideo } || top in PHOTO_DIRS) && (items.none { it.isVideo } || top in VIDEO_DIRS)
    }

    /**
     * In [albums] order, never [source] itself and never an album of the other kind; nothing when [source] is not
     * [mergeable]. A target is [mergeable] itself and, for a device folder, takes every type in [source]. Hidden ones
     * are offered too (the confirm says so). Built-in collections, the Vault and Trash are never albums, so they are
     * never a source or a target.
     */
    fun choices(source: Album, albums: List<Album>): List<Album> {
        if (!mergeable(source)) return emptyList()
        return albums.filter { it.key != source.key && it.virtual == source.virtual && mergeable(it) && (it.virtual || canTake(it.path, source.items)) }
    }

    private const val ANDROID = "android"
    private val PHOTO_DIRS = setOf("dcim", "pictures")
    private val VIDEO_DIRS = PHOTO_DIRS + "movies"

    /** The options sheet offers the merge only when there is somewhere to merge into. */
    fun offered(source: Album, albums: List<Album>): Boolean = choices(source, albums).isNotEmpty()

    /** The album of a confirmed merge that left since it was picked ([present] says which keys exist now), the target first; null when both are there. */
    fun gone(source: Album, target: Album, present: (String) -> Boolean): Album? = when {
        !present(target.key) -> target
        !present(source.key) -> source
        else -> null
    }

    /**
     * A confirmed folder merge against [folders] (the device folders now): the source's files as they are now and the
     * target's path, or [FolderMove.gone], the folder that left since the picker (all its files went), and nothing moves.
     */
    fun folderMove(source: Album, target: Album, folders: List<Album>): FolderMove {
        val now = folders.associateBy { it.key }
        val gone = gone(source, target) { it in now }
        return if (gone != null) FolderMove(emptyList(), "", gone) else FolderMove(now.getValue(source.key).items, now.getValue(target.key).path)
    }
}

/** What a confirmed folder merge moves ([items] into [path]), or the folder that is [gone]. */
data class FolderMove(val items: List<MediaItem>, val path: String, val gone: Album? = null)

/**
 * What the merge confirm has to say (b46): the kind ([own]: albums of the user's own), both names as shown, what the
 * title counts ([joining]: for an album of the user's own the photos new to the target, not ones it holds already
 * ([held]) or ones in Trash; for a folder its files now), which album is hidden or blurred, how many of the source's
 * photos are in Trash ([inTrash]: a folder's stay behind, an own album's come along) or, for an album of the user's own,
 * not on this phone now ([missing]; each member is counted once), and what a folder merge does to the backup ([backup];
 * [cloudCopies]: the source's files have copies in a cloud backup).
 */
data class MergeFacts(
    val own: Boolean,
    val from: String,
    val into: String,
    val joining: List<MediaItem> = emptyList(),
    val held: Int = 0,
    val fromHidden: Boolean = false,
    val intoHidden: Boolean = false,
    val fromBlurred: Boolean = false,
    val intoBlurred: Boolean = false,
    val inTrash: Int = 0,
    val missing: Int = 0,
    val backup: MergeBackup = MergeBackup.NONE,
    val cloudCopies: Boolean = false,
) {
    companion object {
        /** [source] and [target] as they are now, [albums] the user's own, [trashed] the Trash, [backup] the backup's settings. */
        fun of(source: Album, target: Album, prefs: AlbumPrefs, blur: PrivateFolders, trashed: List<MediaItem>, albums: VirtualAlbums, backup: BackupConfig): MergeFacts {
            val base = MergeFacts(
                own = source.virtual,
                from = prefs.nameOf(source),
                into = prefs.nameOf(target),
                fromHidden = prefs.isHidden(source.key),
                intoHidden = prefs.isHidden(target.key),
                fromBlurred = blur.isMarked(source.key),
                intoBlurred = blur.isMarked(target.key),
            )
            if (!source.virtual) {
                // The folders the backup takes, matched as its own plan matches them (BackupSelection.sources).
                val chosen = if (backup.hasDestination) backup.albums.mapTo(HashSet(), BackupSelection::normal) else emptySet()
                val fromBacked = BackupSelection.normal(source.key) in chosen
                val intoBacked = BackupSelection.normal(target.key) in chosen
                return base.copy(
                    joining = source.items,
                    inTrash = trashed.count { Albums.keyOf(it) == source.key },
                    backup = when {
                        fromBacked && !intoBacked -> MergeBackup.LEFT_OUT
                        // A drive "By date" finds the same bytes in the same month's folder and stores nothing new.
                        fromBacked && (backup.isCloud || backup.arrangement == BackupArrangement.MIRROR) -> MergeBackup.STORED_AGAIN
                        else -> MergeBackup.NONE
                    },
                    cloudCopies = fromBacked && backup.isCloud,
                )
            }
            val holds = albums.byKey(target.key)?.members?.mapTo(HashSet()) { it.id } ?: emptySet()
            val bin = trashed.mapTo(HashSet()) { it.id }
            val shown = source.items.mapTo(HashSet()) { it.id }
            val members = albums.byKey(source.key)?.members?.map { it.id } ?: shown.toList()
            // Each member once (review 2, P3 2): held by the target, else shown and joining, else in Trash, else not here.
            val away = members.filter { it !in holds && it !in shown }
            return base.copy(
                joining = source.items.filter { it.id !in holds },
                held = members.count { it in holds },
                inTrash = away.count { it in bin },
                missing = away.count { it !in bin },
            )
        }
    }
}

/** What a folder merge does to the backup, which takes folders ([BackupConfig.albums]; review 2, P2 2). */
enum class MergeBackup {
    /**
     * Nothing to say: no backup, neither folder taken, only the target taken (the files are backed up as any new ones
     * are), or both taken on a drive "By date".
     */
    NONE,

    /** Both taken by a backup that files by folder (the cloud, a drive "Like on this phone"): the moved files are stored again. */
    STORED_AGAIN,

    /** The source is taken and the target is not: the moved files stop being backed up. */
    LEFT_OUT,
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

    /** The options sheet's entry and the picker's title (b46). */
    const val MERGE = "Merge into another album"

    /** A row of the merge picker under the name: "Hidden, " when it is, then the count; a folder also gives its path first. */
    fun mergeRow(album: Album, hidden: Boolean): String {
        val what = if (album.virtual) items(album.count) else "${album.path.trimEnd('/')}, ${SizeFormat.count(album.count)}"
        return if (hidden) "Hidden, $what" else what
    }

    /** "24 photos and 3 videos", "1 photo", "3 videos": the merge confirm's counts. */
    fun photosAndVideos(photos: Int, videos: Int): String {
        fun n(count: Int, one: String) = "${SizeFormat.count(count)} $one${if (count == 1) "" else "s"}"
        return when {
            videos == 0 -> n(photos, "photo")
            photos == 0 -> n(videos, "video")
            else -> "${n(photos, "photo")} and ${n(videos, "video")}"
        }
    }

    /** "Merge 24 photos and 3 videos from Goa into Trips?"; with nothing in [from] now, "Merge Goa into Trips?". */
    fun mergeTitle(items: List<MediaItem>, from: String, into: String): String {
        if (items.isEmpty()) return "Merge $from into $into?"
        val videos = items.count { it.isVideo }
        return "Merge ${photosAndVideos(items.size - videos, videos)} from $from into $into?"
    }

    /**
     * The merge confirm's lines: what happens, what it does to the backup (second, so it is seen at a large font), then
     * each thing to know first. Photos of a hidden album that will show in a visible one, or of a blurred folder that
     * will not be blurred, always get their own line.
     */
    fun mergeLines(m: MergeFacts): List<String> = buildList {
        add(if (m.own) "${m.from} goes away, and the photos stay where they are." else "The files move into ${m.into}. There is no Undo for a move.")
        when (m.backup) {
            MergeBackup.STORED_AGAIN -> add("Your backup follows folders, so it stores the moved files again.")
            MergeBackup.LEFT_OUT -> add("${m.into} is not in your backup, so the moved files stop being backed up.")
            MergeBackup.NONE -> Unit
        }
        if (m.held > 0) {
            add(
                when {
                    m.joining.isEmpty() && m.inTrash == 0 && m.missing == 0 -> "${m.into} already has every photo in ${m.from}."
                    m.held == 1 -> "1 is already in ${m.into}."
                    else -> "${SizeFormat.count(m.held)} are already in ${m.into}."
                },
            )
        }
        if (m.fromHidden && !m.intoHidden) add("${m.from} is hidden. These photos will show in ${m.into}${if (m.own) "" else " and in the timeline"}.")
        if (m.intoHidden && !m.fromHidden) {
            add(if (m.own) "${m.into} is hidden. You will find it in Hidden albums." else "${m.into} is hidden. These photos will leave the timeline and search.")
        }
        if (m.fromBlurred && !m.intoBlurred) add("Thumbnails in ${m.from} are blurred. In ${m.into} they will not be.")
        // Old copies in the cloud keep the blur of the folder they were made in.
        if (m.cloudCopies && m.intoBlurred && !m.fromBlurred) add("Copies already in your cloud backup stay unblurred.")
        if (m.inTrash > 0) {
            val one = m.inTrash == 1
            add(if (m.own) "${items(m.inTrash)} in Trash ${if (one) "comes" else "come"} along too." else "${items(m.inTrash)} in Trash ${if (one) "stays" else "stay"} behind.")
        }
        // An album of the user's own only: a member on a memory card that is out, or gone from the phone.
        if (m.missing > 0) add("${items(m.missing)} not on this phone now ${if (m.missing == 1) "comes" else "come"} along too.")
    }

    /** After a merge of albums of the user's own, with Undo (design 5.26's "Merged with Asha"). */
    fun merged(from: String, into: String): String = "Merged $from into $into"

    /** The album was deleted while the confirm was up: nothing was done. */
    fun mergeGone(name: String): String = "$name is no longer here. Nothing changed."

    /** A folder merge asked while a backup runs: nothing moves. */
    const val MERGE_BACKUP_RUNNING = "A backup is running. Try again when it has finished."

    /** The merge picker once nothing of the same kind is left to merge into. */
    const val NO_MERGE_TARGET = "No other album to merge into now."

    /** An Undo whose photos may have changed since in a way no longer known (a HEIC conversion long ago): nothing is done. */
    const val UNDO_TOO_LATE = "That was too long ago to undo. Nothing changed."

    /** A folder merge whose system dialog was declined. */
    const val NOTHING_MOVED = "Nothing moved"

    /** A name for a new album: the photos' month or span ("December 2026"), made unique among the user's albums. */
    fun suggestName(items: List<MediaItem>, albums: VirtualAlbums, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val base = Albums.spanLabel(Albums.dateSpan(items), zone, locale)?.takeIf { it.length <= VirtualAlbums.MAX_NAME } ?: "New album"
        if (VirtualAlbums.nameProblem(base, albums) == null) return base
        var n = 2
        while (VirtualAlbums.nameProblem("$base $n", albums) != null) n++
        return "$base $n"
    }
}
