package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagKey
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagNames
import com.markfoundry.gallery.domain.TagOp
import com.markfoundry.gallery.domain.TaggedFile

/**
 * One statement and what its question marks stand for (numbers as [Long] or [Int], text as [String]). [skippableOnConstraint]:
 * the upgrade may go on without this one when the database refuses it for a constraint (and for no other reason).
 */
class Stmt(val sql: String, val args: List<Any> = emptyList(), val skippableOnConstraint: Boolean = false)

/** One row of `media_prints`: an entry's own [fileId], the MediaStore id last seen for it and its print. */
class PrintRow(val fileId: Long, val mediaId: Long, val path: String, val name: String, val size: Long, val missingMs: Long)

class LinkRow(val fileId: Long, val tagId: Long)

class RatingRow(val fileId: Long, val stars: Int, val label: Int)

class MetaRow(val key: String, val value: String)

/** Everything a start reads, in the order of [TagsSql.LOAD]. */
class TagRows(val tags: List<Tag>, val prints: List<PrintRow>, val links: List<LinkRow>, val ratings: List<RatingRow>, val meta: List<MetaRow>)

/**
 * The SQL behind [SqliteTagPersistence], apart from it so the JVM tests can run every statement against the desktop
 * `sqlite3` (TagsSqlTest): the schema and its upgrade steps, how each [TagOp] is written, and how rows become a
 * [TagLibrary] again. Running them needs Android's SQLiteDatabase, which only a device has.
 *
 * Why a file of its own and not the library index (`library-index.db`): that file is a cache of MediaStore, rebuilt
 * from scratch on a schema change, a damaged read or when access is withdrawn. Tags, ratings and labels are the user's
 * work and cannot be rebuilt.
 *
 * Tables: `tags` (a name is unique without regard to ASCII case; the app also folds the rest of Unicode before it
 * writes), `media_prints` (one row per photo that has anything: its own `file_id`, the MediaStore id last seen for it and
 * the folder, name and size by which it is found again, [com.markfoundry.gallery.data.SameFile]), `media_tags` and
 * `ratings`, both of which go when their photo or tag does, and `meta` (the counters that keep ids from ever being used
 * twice, and the volumes that held tagged photos).
 */
object TagsSql {
    const val VERSION = 2

    val TABLES = listOf("tags", "media_prints", "media_tags", "ratings", "meta")

    /**
     * Version 1, exactly as the first builds of this feature wrote it (`84d960e` to `1bf9d1d`): a photo is its MediaStore id,
     * `media_id`. Files in this layout exist on the phones that ran those builds, so the step stays and [STEP_2] reads it.
     */
    private val STEP_1 = listOf(
        "CREATE TABLE tags (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, colour INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_prints (media_id INTEGER PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, " +
            "missing_ms INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE media_tags (media_id INTEGER NOT NULL REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
            "tag_id INTEGER NOT NULL REFERENCES tags (id) ON DELETE CASCADE, PRIMARY KEY (media_id, tag_id))",
        "CREATE INDEX media_tags_tag ON media_tags (tag_id)",
        "CREATE TABLE ratings (media_id INTEGER PRIMARY KEY REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
            "stars INTEGER NOT NULL DEFAULT 0, colour_label INTEGER NOT NULL DEFAULT 0)",
    )

    /**
     * Version 2: every photo has its own `file_id` (the old `media_id` becomes both its `file_id` and its last-seen
     * `media_id`, so nothing is lost and nothing needs re-matching), and `meta` holds the counters that keep ids from being
     * used twice. The helper runs this with foreign keys ON, so the children are copied out first and dropped BEFORE
     * `media_prints`: dropping a parent would otherwise cascade-delete every link and rating. Links and ratings that point
     * at nothing (a file written with foreign keys off) are left behind instead of aborting the whole upgrade. Tag names that
     * become the same under Unicode NFC are merged by [collapseNames], which needs Kotlin and runs right after.
     */
    private val STEP_2 = listOf(
        "CREATE TABLE up_prints AS SELECT media_id AS file_id, media_id, path, name, size, missing_ms FROM media_prints",
        "CREATE TABLE up_links AS SELECT media_id AS file_id, tag_id FROM media_tags",
        "CREATE TABLE up_ratings AS SELECT media_id AS file_id, stars, colour_label FROM ratings",
        "DROP TABLE ratings",
        "DROP TABLE media_tags",
        "DROP TABLE media_prints",
        "CREATE TABLE media_prints (file_id INTEGER PRIMARY KEY, media_id INTEGER NOT NULL, path TEXT NOT NULL, name TEXT NOT NULL, " +
            "size INTEGER NOT NULL, missing_ms INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX media_prints_media ON media_prints (media_id)",
        "CREATE TABLE media_tags (file_id INTEGER NOT NULL REFERENCES media_prints (file_id) ON DELETE CASCADE, " +
            "tag_id INTEGER NOT NULL REFERENCES tags (id) ON DELETE CASCADE, PRIMARY KEY (file_id, tag_id))",
        "CREATE INDEX media_tags_tag ON media_tags (tag_id)",
        "CREATE TABLE ratings (file_id INTEGER PRIMARY KEY REFERENCES media_prints (file_id) ON DELETE CASCADE, " +
            "stars INTEGER NOT NULL DEFAULT 0, colour_label INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        "INSERT INTO media_prints (file_id, media_id, path, name, size, missing_ms) SELECT file_id, media_id, path, name, size, missing_ms FROM up_prints",
        "INSERT INTO media_tags (file_id, tag_id) SELECT file_id, tag_id FROM up_links " +
            "WHERE file_id IN (SELECT file_id FROM media_prints) AND tag_id IN (SELECT id FROM tags)",
        "INSERT INTO ratings (file_id, stars, colour_label) SELECT file_id, stars, colour_label FROM up_ratings " +
            "WHERE file_id IN (SELECT file_id FROM media_prints)",
        "INSERT INTO meta (key, value) SELECT 'next_tag_id', CAST(COALESCE(MAX(id), 0) + 1 AS TEXT) FROM tags",
        "INSERT INTO meta (key, value) SELECT 'next_file_id', CAST(COALESCE(MAX(file_id), 0) + 1 AS TEXT) FROM media_prints",
        "DROP TABLE up_ratings",
        "DROP TABLE up_links",
        "DROP TABLE up_prints",
    )

    /**
     * Version 1 came in TWO layouts, both stamped version 1: [STEP_1] (the first builds, `media_id`) and the one the next
     * builds wrote (`bb96b37` to `d16dfb2`: a `file_id` on `media_prints`, `media_tags` and `ratings`, and `meta`). A file
     * of the second layout already has what [STEP_2] builds, so it only needs the counters ([upgradeStatements] picks the
     * way from the columns the file really has, never from its version number).
     */
    private val STEP_2_FROM_FILE_ID = listOf(
        "CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        raiseCounter("next_tag_id", "id", "tags"),
        raiseCounter("next_file_id", "file_id", "media_prints"),
    )

    /** A counter put past every id in use, and never lowered if it is higher already. */
    private fun raiseCounter(key: String, column: String, table: String) =
        "INSERT INTO meta (key, value) SELECT '$key', CAST(COALESCE(MAX($column), 0) + 1 AS TEXT) FROM $table WHERE true " +
            "ON CONFLICT (key) DO UPDATE SET value = CASE WHEN CAST(excluded.value AS INTEGER) > CAST(meta.value AS INTEGER) THEN excluded.value ELSE meta.value END"

    /**
     * `STEPS[v - 1]` brings a file from version v - 1 to v; the first creates version 1. A step never loses what is stored
     * (a table, a column or an index added, or, as in version 2, a table rebuilt with every row copied across). A file from a
     * NEWER app is never opened for writing: see [openVerdict].
     */
    val STEPS: List<List<String>> = listOf(STEP_1, STEP_2)

    /**
     * The statements that upgrade a file that has [oldVersion] stamped, given the columns its `media_tags` table really has
     * ([mediaTagsColumns], from `PRAGMA table_info`): a version 1 file that already has `file_id` is of the second layout and
     * needs only the counters; anything else runs the steps as they are.
     */
    fun upgradeStatements(oldVersion: Int, newVersion: Int, mediaTagsColumns: Set<String>): List<String> {
        val from = oldVersion.coerceAtLeast(0)
        if (from == 1 && newVersion >= 2 && "file_id" in mediaTagsColumns) return STEP_2_FROM_FILE_ID + statementsFor(2, newVersion)
        return statementsFor(from, newVersion)
    }

    /** A tag as the `tags` table holds it, for [collapseNames]. */
    class TagNameRow(val id: Long, val name: String, val colour: Int)

    /**
     * The statements that make tag names unique the way the app compares them (NFC, then Unicode lower case) in a file made
     * before it did: tags whose names are the same by that rule become one (the lowest id stays, its first spelling
     * is kept as NFC, it takes the dropped tags' photos and a colour if it had none). The database's own rule (unique without
     * regard to ASCII case) is checked only when the survivor's name is rewritten, after the others are gone, so the merge
     * can never abort the upgrade. Runs after the steps, on the current layout, in the helper's transaction: a refused rename
     * is skipped, any other failure rolls the whole upgrade back ([TagsUpgrade]).
     */
    fun collapseNames(rows: List<TagNameRow>): List<Stmt> = buildList {
        for (group in rows.sortedBy { it.id }.groupBy { TagNames.key(it.name) }.values) {
            val keep = group.first()
            for (dup in group.drop(1)) {
                add(Stmt("INSERT OR IGNORE INTO media_tags (file_id, tag_id) SELECT file_id, ? FROM media_tags WHERE tag_id = ?", listOf(keep.id, dup.id)))
                add(Stmt(DELETE_TAG, listOf(dup.id)))
            }
            val colour = group.firstOrNull { it.colour != 0 }?.colour ?: 0
            if (colour != keep.colour) add(Stmt("UPDATE tags SET colour = ? WHERE id = ?", listOf(colour, keep.id)))
            val name = TagNames.clean(keep.name).ifEmpty { keep.name }
            // The only statement that may be refused for a constraint (a name that is taken): the tag then keeps its spelling.
            if (name != keep.name) add(Stmt("UPDATE tags SET name = ? WHERE id = ?", listOf(name, keep.id), skippableOnConstraint = true))
        }
    }

    /** The version from which [collapseNames] has to run when a file is upgraded past it. */
    const val NAMES_COLLAPSE_VERSION = 2

    /** The statements that take a file from [oldVersion] (0 for none) to [newVersion]. */
    fun statementsFor(oldVersion: Int, newVersion: Int, steps: List<List<String>> = STEPS): List<String> {
        val from = oldVersion.coerceAtLeast(0)
        val to = newVersion.coerceAtMost(steps.size)
        return if (from >= to) emptyList() else steps.subList(from, to).flatten()
    }

    /** What to do with a file whose stored version is [stored] when this app's is [ours]. */
    enum class OpenVerdict { CREATE, UPGRADE, AS_IS, TOO_NEW }

    /**
     * A file from a newer version of the app is TOO_NEW: it must not be opened for writing, because lowering its stored
     * version would make a later upgrade run steps that were already run (and fail), and because this app does not know what
     * the newer one added. The caller refuses to open it (the tags then show as unreadable, and nothing is written).
     */
    fun openVerdict(stored: Int, ours: Int = VERSION): OpenVerdict = when {
        stored == 0 -> OpenVerdict.CREATE
        stored < ours -> OpenVerdict.UPGRADE
        stored == ours -> OpenVerdict.AS_IS
        else -> OpenVerdict.TOO_NEW
    }

    /**
     * The names a damaged file is kept under, tried in order: the first that does not exist yet. All are taken: null, and the
     * damaged file stays where it is (a copy is never overwritten and the file is never deleted).
     */
    val BACKUP_SUFFIXES = listOf(".bak", ".bak2", ".bak3")

    fun backupSuffix(taken: (String) -> Boolean): String? = BACKUP_SUFFIXES.firstOrNull { !taken(it) }

    /** The journal files SQLite keeps next to a database; a file moved aside takes its own with it. */
    val SIDECARS = listOf("-journal", "-wal", "-shm")

    /** Every name that can be beside tags.db (settings/PrivacyReport.kt counts them in its size). */
    val companionSuffixes: List<String> = SIDECARS + BACKUP_SUFFIXES.flatMap { b -> listOf(b) + SIDECARS.map { b + it } } + TagFiles.KEPT_MARKER

    /** What a start reads, as [TagRows]. */
    val LOAD = listOf(
        "SELECT id, name, colour FROM tags ORDER BY id",
        "SELECT file_id, media_id, path, name, size, missing_ms FROM media_prints",
        "SELECT file_id, tag_id FROM media_tags",
        "SELECT file_id, stars, colour_label FROM ratings",
        "SELECT key, value FROM meta",
    )

    const val UPSERT_TAG = "INSERT INTO tags (id, name, colour) VALUES (?, ?, ?) ON CONFLICT (id) DO UPDATE SET name = excluded.name, colour = excluded.colour"
    const val DELETE_TAG = "DELETE FROM tags WHERE id = ?"
    const val DELETE_PRINT = "DELETE FROM media_prints WHERE file_id = ?"
    const val UPSERT_PRINT = "INSERT INTO media_prints (file_id, media_id, path, name, size, missing_ms) VALUES (?, ?, ?, ?, ?, ?) " +
        "ON CONFLICT (file_id) DO UPDATE SET media_id = excluded.media_id, path = excluded.path, name = excluded.name, size = excluded.size, missing_ms = excluded.missing_ms"
    const val INSERT_LINK = "INSERT OR IGNORE INTO media_tags (file_id, tag_id) VALUES (?, ?)"
    const val DELETE_LINKS = "DELETE FROM media_tags WHERE file_id = ?"
    const val UPSERT_RATING = "INSERT INTO ratings (file_id, stars, colour_label) VALUES (?, ?, ?) " +
        "ON CONFLICT (file_id) DO UPDATE SET stars = excluded.stars, colour_label = excluded.colour_label"
    const val DELETE_RATING = "DELETE FROM ratings WHERE file_id = ?"
    const val DELETE_ALL_PRINTS = "DELETE FROM media_prints"
    const val DELETE_ALL_TAGS = "DELETE FROM tags"

    /** A counter only ever goes up, whatever is asked: the database keeps the larger of the stored and the new value. */
    const val RAISE_COUNTER = "INSERT INTO meta (key, value) VALUES (?, ?) " +
        "ON CONFLICT (key) DO UPDATE SET value = CASE WHEN CAST(excluded.value AS INTEGER) > CAST(meta.value AS INTEGER) THEN excluded.value ELSE meta.value END"
    const val PUT_META = "INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value"
    const val DELETE_META = "DELETE FROM meta WHERE key = ?"

    const val NEXT_TAG_ID = "next_tag_id"
    const val NEXT_FILE_ID = "next_file_id"
    const val VOLUMES = "volumes"
    const val KEPT_COPY = "kept_copy"

    /** Every fixed statement, for the schema check. */
    val ALL_STATEMENTS = listOf(
        UPSERT_TAG, DELETE_TAG, DELETE_PRINT, UPSERT_PRINT, INSERT_LINK, DELETE_LINKS, UPSERT_RATING, DELETE_RATING,
        DELETE_ALL_PRINTS, DELETE_ALL_TAGS, RAISE_COUNTER, PUT_META, DELETE_META,
    )

    /**
     * How [op] is written. PutFile is an upsert of that one entry: its print row is updated in place (never deleted, so
     * nothing else cascades away), its links are the ones it has now (its own links that it no longer has go; no other
     * entry is touched), its rating is set or removed.
     */
    fun render(op: TagOp): List<Stmt> = when (op) {
        is TagOp.PutTag -> listOf(Stmt(UPSERT_TAG, listOf(op.tag.id, op.tag.name, op.tag.colour)))
        is TagOp.DeleteTag -> listOf(Stmt(DELETE_TAG, listOf(op.id)))
        is TagOp.DeleteFiles -> op.fileIds.map { Stmt(DELETE_PRINT, listOf(it)) }
        is TagOp.SetCounters -> listOf(
            Stmt(RAISE_COUNTER, listOf(NEXT_TAG_ID, op.nextTagId.toString())),
            Stmt(RAISE_COUNTER, listOf(NEXT_FILE_ID, op.nextFileId.toString())),
        )
        is TagOp.SetVolumes -> listOf(Stmt(PUT_META, listOf(VOLUMES, encodeVolumes(op.names))))
        is TagOp.SetKeptCopy -> listOf(if (op.on) Stmt(PUT_META, listOf(KEPT_COPY, "1")) else Stmt(DELETE_META, listOf(KEPT_COPY)))
        is TagOp.PutFile -> buildList {
            val f = op.file
            add(Stmt(UPSERT_PRINT, listOf(f.fileId, f.key.id, f.key.path, f.key.name, f.key.size, f.missingSinceMs)))
            val tags = f.tagIds.sorted()
            if (tags.isEmpty()) {
                add(Stmt(DELETE_LINKS, listOf(f.fileId)))
            } else {
                add(Stmt("DELETE FROM media_tags WHERE file_id = ? AND tag_id NOT IN (${tags.joinToString(",") { "?" }})", listOf<Any>(f.fileId) + tags))
                for (t in tags) add(Stmt(INSERT_LINK, listOf(f.fileId, t)))
            }
            if (f.stars > 0 || f.label > 0) add(Stmt(UPSERT_RATING, listOf(f.fileId, f.stars, f.label))) else add(Stmt(DELETE_RATING, listOf(f.fileId)))
        }
    }

    /** Everything stored replaced by [library]: the statements of a full rewrite (after a failed write, to heal the file). */
    fun rewrite(library: TagLibrary): List<Stmt> = buildList {
        add(Stmt(DELETE_ALL_PRINTS))
        add(Stmt(DELETE_ALL_TAGS))
        for (t in library.tags) addAll(render(TagOp.PutTag(t)))
        for (f in library.entries) addAll(render(TagOp.PutFile(f)))
        addAll(render(TagOp.SetCounters(library.nextTagId, library.nextFileId)))
        addAll(render(TagOp.SetVolumes(library.volumes)))
        addAll(render(TagOp.SetKeptCopy(library.keptCopy)))
    }

    private fun encodeVolumes(names: Set<String>): String = names.sorted().joinToString("\n")

    private fun decodeVolumes(raw: String?): Set<String> = raw.orEmpty().split('\n').filter { it.isNotBlank() }.toSet()

    /** The rows of [LOAD] as a library; links to a tag that is gone and photos with nothing left are dropped. */
    fun assemble(rows: TagRows): TagLibrary {
        val linked = rows.links.groupBy({ it.fileId }, { it.tagId })
        val rated = rows.ratings.associateBy { it.fileId }
        val meta = rows.meta.associate { it.key to it.value }
        val files = rows.prints.map { p ->
            TaggedFile(
                fileId = p.fileId,
                key = TagKey(p.mediaId, p.path, p.name, p.size),
                tagIds = linked[p.fileId].orEmpty().toSet(),
                stars = rated[p.fileId]?.stars ?: 0,
                label = rated[p.fileId]?.label ?: 0,
                missingSinceMs = p.missingMs,
            )
        }
        return TagLibrary.of(
            rows.tags,
            files,
            nextTagId = meta[NEXT_TAG_ID]?.toLongOrNull() ?: 1,
            nextFileId = meta[NEXT_FILE_ID]?.toLongOrNull() ?: 1,
            volumes = decodeVolumes(meta[VOLUMES]),
            keptCopy = meta[KEPT_COPY] == "1",
        )
    }
}
