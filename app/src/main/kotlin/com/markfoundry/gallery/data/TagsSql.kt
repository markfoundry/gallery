package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagKey
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import com.markfoundry.gallery.domain.TaggedFile

/** One statement and what its question marks stand for (numbers as [Long] or [Int], text as [String]). */
class Stmt(val sql: String, val args: List<Any> = emptyList())

class PrintRow(val id: Long, val path: String, val name: String, val size: Long, val missingMs: Long)

class LinkRow(val mediaId: Long, val tagId: Long)

class RatingRow(val mediaId: Long, val stars: Int, val label: Int)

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
 * writes), `media_prints` (one row per photo that has anything: its id and the folder, name and size by which it is
 * found again, [com.markfoundry.gallery.data.SameFile]), `media_tags` and `ratings`, both of which go when their photo or
 * tag does. The `media_id` of the design is the id of `media_prints`.
 */
object TagsSql {
    const val VERSION = 1

    val TABLES = listOf("tags", "media_prints", "media_tags", "ratings")

    /**
     * `STEPS[v - 1]` brings a file from version v - 1 to v; the first creates version 1. A step only ever adds (a table, a
     * column, an index), so an upgrade keeps what is stored and an older app reading a newer file still understands it.
     */
    val STEPS: List<List<String>> = listOf(
        listOf(
            "CREATE TABLE tags (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE, colour INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE media_prints (media_id INTEGER PRIMARY KEY, path TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, " +
                "missing_ms INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE media_tags (media_id INTEGER NOT NULL REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
                "tag_id INTEGER NOT NULL REFERENCES tags (id) ON DELETE CASCADE, PRIMARY KEY (media_id, tag_id))",
            "CREATE INDEX media_tags_tag ON media_tags (tag_id)",
            "CREATE TABLE ratings (media_id INTEGER PRIMARY KEY REFERENCES media_prints (media_id) ON DELETE CASCADE, " +
                "stars INTEGER NOT NULL DEFAULT 0, colour_label INTEGER NOT NULL DEFAULT 0)",
        ),
    )

    /** The statements that take a file from [oldVersion] (0 for none) to [newVersion]. */
    fun statementsFor(oldVersion: Int, newVersion: Int, steps: List<List<String>> = STEPS): List<String> {
        val from = oldVersion.coerceAtLeast(0)
        val to = newVersion.coerceAtMost(steps.size)
        return if (from >= to) emptyList() else steps.subList(from, to).flatten()
    }

    /** What a start reads, in the order [assemble] takes it. */
    val LOAD = listOf(
        "SELECT id, name, colour FROM tags ORDER BY id",
        "SELECT media_id, path, name, size, missing_ms FROM media_prints",
        "SELECT media_id, tag_id FROM media_tags",
        "SELECT media_id, stars, colour_label FROM ratings",
    )

    const val UPSERT_TAG = "INSERT INTO tags (id, name, colour) VALUES (?, ?, ?) ON CONFLICT (id) DO UPDATE SET name = excluded.name, colour = excluded.colour"
    const val DELETE_TAG = "DELETE FROM tags WHERE id = ?"
    const val DELETE_PRINT = "DELETE FROM media_prints WHERE media_id = ?"
    const val INSERT_PRINT = "INSERT INTO media_prints (media_id, path, name, size, missing_ms) VALUES (?, ?, ?, ?, ?)"
    const val INSERT_LINK = "INSERT INTO media_tags (media_id, tag_id) VALUES (?, ?)"
    const val INSERT_RATING = "INSERT INTO ratings (media_id, stars, colour_label) VALUES (?, ?, ?)"
    const val DELETE_ALL_PRINTS = "DELETE FROM media_prints"
    const val DELETE_ALL_TAGS = "DELETE FROM tags"

    /** Every fixed statement, for the schema check. */
    val ALL_STATEMENTS = listOf(UPSERT_TAG, DELETE_TAG, DELETE_PRINT, INSERT_PRINT, INSERT_LINK, INSERT_RATING, DELETE_ALL_PRINTS, DELETE_ALL_TAGS)

    /** How [op] is written: PutFile replaces everything stored for the photo (and for the id it had before). */
    fun render(op: TagOp): List<Stmt> = when (op) {
        is TagOp.PutTag -> listOf(Stmt(UPSERT_TAG, listOf(op.tag.id, op.tag.name, op.tag.colour)))
        is TagOp.DeleteTag -> listOf(Stmt(DELETE_TAG, listOf(op.id)))
        is TagOp.DeleteFiles -> op.ids.map { Stmt(DELETE_PRINT, listOf(it)) }
        is TagOp.PutFile -> buildList {
            val f = op.file
            op.replacing?.takeIf { it != f.key.id }?.let { add(Stmt(DELETE_PRINT, listOf(it))) }
            add(Stmt(DELETE_PRINT, listOf(f.key.id)))
            add(Stmt(INSERT_PRINT, listOf(f.key.id, f.key.path, f.key.name, f.key.size, f.missingSinceMs)))
            for (t in f.tagIds.sorted()) add(Stmt(INSERT_LINK, listOf(f.key.id, t)))
            if (f.stars > 0 || f.label > 0) add(Stmt(INSERT_RATING, listOf(f.key.id, f.stars, f.label)))
        }
    }

    /** Everything stored replaced by [library]: the statements of a full rewrite (after a failed write, to heal the file). */
    fun rewrite(library: TagLibrary): List<Stmt> = buildList {
        add(Stmt(DELETE_ALL_PRINTS))
        add(Stmt(DELETE_ALL_TAGS))
        for (t in library.tags) addAll(render(TagOp.PutTag(t)))
        for (f in library.entries) addAll(render(TagOp.PutFile(f)))
    }

    /** The rows of [LOAD] as a library; links to a tag that is gone and photos with nothing left are dropped. */
    fun assemble(tags: List<Tag>, prints: List<PrintRow>, links: List<LinkRow>, ratings: List<RatingRow>): TagLibrary {
        val linked = links.groupBy({ it.mediaId }, { it.tagId })
        val rated = ratings.associateBy { it.mediaId }
        val files = prints.map { p ->
            TaggedFile(
                key = TagKey(p.id, p.path, p.name, p.size),
                tagIds = linked[p.id].orEmpty().toSet(),
                stars = rated[p.id]?.stars ?: 0,
                label = rated[p.id]?.label ?: 0,
                missingSinceMs = p.missingMs,
            )
        }
        return TagLibrary.of(tags, files)
    }
}
