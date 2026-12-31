package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.data.CloudPart
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem

/**
 * The moved tiles Photos draws now: where a tile's object id is looked up by its tile id (no item carries one). Set with every list made, before
 * it is published, so a tile never asks for an id its list does not have yet.
 */
object CloudTileIndex {
    @Volatile var tiles: MovedTiles = MovedTiles.EMPTY

    /** An object id: 64 lower-case hex. */
    const val ID_LENGTH = 64

    fun objectOf(tileId: Long): String? = tiles.objectOf(tileId)
}

/**
 * What the Photos grid shows: everything, only what is on this phone, only what this phone moved to the cloud, or only the phone's files
 * that are not backed up as they are now ([BackupMarks]).
 */
enum class GridFilter { ALL, ON_PHONE, CLOUD_ONLY, NOT_BACKED_UP }

/**
 * One photo or video this phone moved to the cloud (Move to cloud, Free up space): what its record says, as the grid needs it. A port: the
 * records are the free-up store's ([MovedRecords]), and nothing here reads them itself.
 */
data class MovedItem(
    /** The object's id in the bucket: 64 lower-case hex (the record's copy path without its `o/`). Never logged. */
    val objectId: String,
    /** The library id it had on this phone. While it is in Trash, "Put them back" brings this id back. */
    val mediaId: Long,
    val name: String,
    val folder: String,
    val mime: String,
    val isVideo: Boolean,
    val sizeBytes: Long,
    /** The date the grid showed it under before the move. */
    val takenMs: Long,
    /** While this phone still has it in Trash: when Android deletes it for good (epoch seconds); 0 once it is gone from the phone. */
    val inTrashUntilSec: Long = 0,
    /** When it was moved: of two moves of one file, the later one is the photo. */
    val movedAtMs: Long = 0,
    /** The look after the move found its copy gone or changed. */
    val lost: Boolean = false,
)

/**
 * A file the backup's ledger files under a moved object: where a restore put it (its folder and name, as the ledger keys it) and its size
 * then. While the library has that file, the photo is on the phone.
 */
data class PhoneCopy(val path: String, val sizeBytes: Long) {
    companion object {
        /** The folder and name of a ledger key: a key of two files that share them ends in `#` and a library id. */
        fun pathOf(key: String): String {
            val at = key.lastIndexOf('#')
            return if (at > 0 && at < key.length - 1 && key.substring(at + 1).all(Char::isDigit)) key.substring(0, at) else key
        }
    }
}

/**
 * The moved items as tiles of the Photos grid (the thin slice of docs/MOVE_TO_CLOUD.md, section 1.3): **only what this phone moved is a cloud
 * tile**. A file that is merely not on this phone (a screenshot put in Trash, a duplicate Cleanup removed, the JPEG a conversion replaced, an
 * older version of an edited photo) is never one; it stays in the Cloud library's "Not on this phone". Pure.
 */
class MovedTiles private constructor(
    /** The stand-ins (the timeline sorts them in with the phone's). */
    val items: List<MediaItem>,
    /** The record of each of [items], in their order. */
    val moved: List<MovedItem>,
) {
    private val byTile: Map<Long, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) { HashMap<Long, Int>(items.size * 2).apply { items.forEachIndexed { i, item -> put(item.id, i) } } }

    /** The record of the tile [tileId]; null for a library item (whose id is never negative) and for an id that is not a tile of these. */
    fun of(tileId: Long): MovedItem? = if (tileId >= 0 || items.isEmpty()) null else byTile[tileId]?.let(moved::get)

    /** The object id of a tile: looked up here, never carried by the item. */
    fun objectOf(tileId: Long): String? = of(tileId)?.objectId

    /** Whether [objectId] is a tile of these. */
    fun has(objectId: String): Boolean = moved.any { it.objectId == objectId }

    /** Whether the look after the move found the copy of [objectId] gone: then only "Put back on this phone" is left for it. */
    fun lost(objectId: String): Boolean = moved.any { it.objectId == objectId && it.lost }

    /** When the photo of the object [objectId] was moved off this phone (epoch ms); 0 for an object these tiles do not show. */
    fun movedAt(objectId: String): Long = moved.firstOrNull { it.objectId == objectId }?.movedAtMs ?: 0

    /**
     * The file this phone still has in Trash for the object [objectId], as the item a Restore request is made of (its former library id); null
     * once Android deleted it, and for an object these tiles do not show.
     */
    fun inTrash(objectId: String): MediaItem? {
        val at = moved.indexOfFirst { it.objectId == objectId }
        if (at < 0 || moved[at].inTrashUntilSec <= 0) return null
        return items[at].copy(id = moved[at].mediaId, cloud = null)
    }

    /** The object ids of the cloud tiles of [shown], in its order: what the Cloud viewer pages over. */
    fun idsIn(shown: List<MediaItem>): List<String> = shown.mapNotNull { if (it.isCloudOnly) objectOf(it.id) else null }

    companion object {
        val EMPTY = MovedTiles(emptyList(), emptyList())

        /** The first 63 bits of an object id with the sign set (the cloud library's `CloudTiles.tileId`: a test holds them equal); null when [objectId] is not one. */
        fun baseTileId(objectId: String): Long? {
            if (objectId.length != 64 || objectId.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            return objectId.take(16).toULong(16).toLong() or Long.MIN_VALUE
        }

        /**
         * The tiles of [records], given the library as it is now and what the user removed from Photos ([hidden], object ids). A record gets
         * **no** tile when:
         *
         * 1. its id is not an object id (a record that is not a bucket's);
         * 2. the user removed it from Photos ([hidden]);
         * 3. its library id is in [local] again (put back from Trash) **and that file is still it** (the same folder and name; its size may
         *    have changed, an edit in place keeps both): the phone's own tile shows it, never both. A library that was rebuilt and gave the
         *    id to another file hides nothing;
         * 4. the library has a file of its folder, name and size under another id (restored from the bucket to where it was), or the file
         *    the backup's ledger files under its object ([copies]: a restore's row, wherever it put the file): it is on the phone again;
         * 5. a later record moved the same file again (the same folder, name and date): it is an older version, never a tile;
         * 6. another record names the same object (one object, one tile).
         *
         * **Tile ids:** of two objects that share their first 63 bits, the lower full id keeps the base id and the other gets the next one
         * that is free, whatever order the records come in. **Grid keys:** a tile whose file is still in Trash keeps its library id as its key,
         * unless a library file or another tile has that key: then its tile id. So no two items of the merged list ever share a key (a lazy
         * grid crashes on one). **Its own file:** a tile is drawn from the Trash file of its library id only when [trash] has a file under
         * that id with the record's size and date (`CloudPart.ownFile`): after the system rebuilt its media list the id can be another file's.
         */
        fun of(
            records: List<MovedItem>,
            local: List<MediaItem>,
            hidden: Set<String> = emptySet(),
            copies: Map<String, List<PhoneCopy>> = emptyMap(),
            trash: List<MediaItem> = emptyList(),
        ): MovedTiles {
            if (records.isEmpty()) return EMPTY
            // What this phone's Trash holds now, by library id: a record's id is its file only while the size and the date still match.
            val binned = if (trash.isEmpty()) emptyMap() else trash.associateBy { it.id }
            val onPhone = HashMap<Long, MediaItem>(local.size * 2)
            // Every file of the library by its folder, name and size.
            val files = HashSet<String>(local.size * 2)
            // And by its size and the moment it was taken: the same bytes under another name or in another folder.
            val shots = HashSet<Long>(local.size * 2)
            for (item in local) {
                onPhone[item.id] = item
                files += fileOf(item.relativePath + item.name, item.sizeBytes)
                if (item.takenMs > 0 && item.dateSource == DateSource.TAKEN) shots += shotOf(item.sizeBytes, item.takenMs)
            }
            // Of one file (its folder, name and date) moved more than once, only the last move is the photo; the ones before are older versions.
            val last = HashMap<String, MovedItem>()
            for (r in records) last.merge(lineOf(r), r) { a, b -> if (b.movedAtMs > a.movedAtMs || b.movedAtMs == a.movedAtMs && b.objectId < a.objectId) b else a }
            // The lower id first: what is kept, and which id it gets, does not depend on the order given.
            val order = records.sortedWith(compareBy<MovedItem>({ it.objectId }, { -it.movedAtMs }, { it.mediaId }))
            val tiles = HashSet<Long>()
            val keys = HashSet<Long>()
            val objects = HashSet<String>()
            val items = ArrayList<MediaItem>()
            val moved = ArrayList<MovedItem>()
            for (r in order) {
                val base = baseTileId(r.objectId) ?: continue
                if (r.objectId in hidden) continue
                val back = onPhone[r.mediaId]
                if (back != null && back.relativePath == r.folder && back.name == r.name) continue
                // By folder, name and size, not by the modified time (a file a restore wrote has its own): another photo of that folder,
                // name and exact size hides the tile too, which errs towards the phone's file being shown once.
                // A photo that came back by another way (saved from a chat, copied to Download) under another name: the same size and the
                // same moment taken. It errs the same way: another photo of that exact size taken in that very millisecond hides the tile.
                if (r.takenMs > 0 && shotOf(r.sizeBytes, r.takenMs) in shots) continue
                if (fileOf(r.folder + r.name, r.sizeBytes) in files || copies[r.objectId]?.any { fileOf(it.path, it.sizeBytes) in files } == true) continue
                if (last[lineOf(r)]?.objectId != r.objectId || !objects.add(r.objectId)) continue
                var tile = base
                while (!tiles.add(tile)) tile = if (tile == -1L) Long.MIN_VALUE else tile + 1
                // Its own library id while the file is in Trash, when nothing else in the list has it.
                val former = r.mediaId.takeIf { r.inTrashUntilSec > 0 && it > 0 && back == null && it !in keys }
                keys += former ?: tile
                moved += r
                items += MediaItem(
                    id = tile, isVideo = r.isVideo, mime = r.mime, name = r.name, takenMs = r.takenMs,
                    dateSource = if (r.takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = r.sizeBytes, width = 0, height = 0,
                    durationMs = 0, bucket = r.folder.trimEnd('/').substringAfterLast('/'), relativePath = r.folder, favorite = false,
                    addedSec = r.takenMs / 1000, modifiedSec = r.takenMs / 1000,
                    cloud = CloudPart(
                        inTrashUntilSec = r.inTrashUntilSec, formerMediaId = r.mediaId, lost = r.lost, gridKey = former,
                        ownFile = former != null && binned[r.mediaId].let { it != null && it.sizeBytes == r.sizeBytes && it.takenMs == r.takenMs },
                    ),
                )
            }
            return MovedTiles(items, moved)
        }

        private fun fileOf(path: String, sizeBytes: Long): String = "$path\u0000$sizeBytes"

        private fun shotOf(sizeBytes: Long, takenMs: Long): Long = sizeBytes * 1_000_003L xor takenMs

        private fun lineOf(r: MovedItem): String = "${r.folder}\u0000${r.name}\u0000${r.takenMs}"

        /**
         * The list the timeline is made of: **the very list given** when nothing was moved (or the filter is "On this phone"), so a phone that
         * never moved a photo draws exactly what it drew before; else the library and the tiles, sorted together by the timeline.
         */
        fun merged(local: List<MediaItem>, tiles: MovedTiles, filter: GridFilter, marks: BackupMarks = BackupMarks.NONE): List<MediaItem> = when {
            // Phone files only (a moved photo is backed up by what it is); with no destination the filter holds nothing back.
            filter == GridFilter.NOT_BACKED_UP -> marks.notBackedUp(local)
            filter == GridFilter.ON_PHONE || tiles.items.isEmpty() && filter == GridFilter.ALL -> local
            filter == GridFilter.CLOUD_ONLY -> tiles.items
            else -> ArrayList<MediaItem>(local.size + tiles.items.size).apply {
                addAll(local)
                addAll(tiles.items)
            }
        }
    }
}
