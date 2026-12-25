package com.markfoundry.gallery.data

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.domain.FilePrint
import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagChange
import com.markfoundry.gallery.domain.TagIdChange
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagOp
import com.markfoundry.gallery.domain.TagUndo
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What [TagStore.remap] did, for the caller that is about to replace a file (a conversion, an edit that replaces the original). */
sealed interface RemapResult {
    /** [count] files' tags moved to the new file and are on disk (0: the old file had none). The original may go. */
    data class Moved(val count: Int) : RemapResult

    /** [count] moved on screen, but they could not be written to disk. Keep the original: its tags would be lost on a restart. */
    data class NotSaved(val count: Int) : RemapResult

    /** The saved tags could not be read, so nothing was moved and nothing can be. Keep the original. */
    data object Refused : RemapResult

    /** True only when the tags are safe on the new file, or there were none to move. */
    val canTrashOriginal: Boolean get() = this is Moved
}

/** Where tags are kept: read once at start, then each change's [TagOp]s written in order. */
interface TagPersistence {
    /** What was saved, or null when the file cannot be read (the store then writes NOTHING until a read works: [TagStore.unreadable]). */
    fun load(): TagLibrary?

    /** Runs [ops] in one transaction; throws when they cannot all be written. */
    fun apply(ops: List<TagOp>)

    /** Replaces everything stored with [library] (heals the file after a failed write). */
    fun rewrite(library: TagLibrary)

    /**
     * True while a damaged file was moved aside and a new one started and the notice "a copy was kept" is not saved yet. The store
     * then keeps the notice (it is written with the tags, so it survives a restart) until the user dismisses it. Asking does not
     * change the answer: only [clearKeptCopy] does, so a restart before the notice reached the disk still finds it.
     */
    fun keptCopy(): Boolean = false

    /** The notice is on disk (or was dismissed): [keptCopy] is false from now on. */
    fun clearKeptCopy() {}
}

/**
 * The user's tags, ratings and colour labels. [flow] holds them as one [TagLibrary]; a change is applied to it at once
 * (the screens follow) and written to the database on one background thread, in order. A write that fails does not
 * lose the change on screen: the whole library is written again, and if that fails the app goes on in memory and
 * says so in the log. Tags live only in the app's own database, never in the photo files (docs/TAGS.md).
 *
 * When the file cannot be read (after [loadAttempts] tries) the store is [unreadable]: it holds an empty library, accepts
 * no change and writes NOTHING, so the saved tags can never be renamed, merged or overwritten by a session that did not
 * see them. [retryLoad] tries again; the screens show a notice with a button for it.
 */
class TagStore internal constructor(
    private val persistence: TagPersistence,
    private val writer: Executor,
    private val clock: () -> Long = System::currentTimeMillis,
    loadAttempts: Int = LOAD_ATTEMPTS,
    retryPauseMs: Long = RETRY_PAUSE_MS,
) {
    private val state = MutableStateFlow(TagLibrary.EMPTY)
    private val unreadableState = MutableStateFlow(false)

    /**
     * True after a write and the full rewrite that follows it both failed: what is on screen is not all on disk. It stays
     * true until a full rewrite of the library as it is succeeds, so a later small write that works can never hide the change
     * that was lost.
     */
    @Volatile private var notOnDisk = false

    /** The number of the newest queued write: while [notOnDisk] only that one rewrites the library, the older ones are covered by it. */
    private val newestWrite = AtomicInteger()

    init {
        var loaded: TagLibrary? = null
        for (attempt in 1..loadAttempts.coerceAtLeast(1)) {
            loaded = persistence.load()
            if (loaded != null) break
            if (attempt < loadAttempts && retryPauseMs > 0) Thread.sleep(retryPauseMs)
        }
        if (loaded != null) {
            state.value = loaded.warm()
            offerKeptCopyNotice()
        } else {
            unreadableState.value = true
        }
    }

    /**
     * Turns the notice on when the file just read is a new one started in place of a damaged one (it is written like any change; the
     * marker goes only once that write worked). A file that already has the notice saved just drops the marker.
     */
    private fun offerKeptCopyNotice() {
        if (!persistence.keptCopy()) return
        if (update { it.setKeptCopy(true) } == null) persistence.clearKeptCopy()
    }

    /** Everything, as of the last change. */
    val flow: StateFlow<TagLibrary> = state.asStateFlow()

    val library: TagLibrary get() = state.value

    /** True while the saved tags could not be read: nothing is shown, changed or written (see the class comment). */
    val unreadable: StateFlow<Boolean> = unreadableState.asStateFlow()

    /**
     * True when the saved tags are on screen and everything on screen is on disk: a conversion that needs to move tags can go on.
     * False while [unreadable] or after a write failed that no later rewrite has healed ([remap] would say no for every photo).
     */
    val healthy: Boolean get() = !unreadableState.value && !notOnDisk

    /** Reads the file again after a failed start; true when the tags are on screen (also when they already were). Not on the main thread. */
    fun retryLoad(): Boolean = synchronized(this) {
        if (!unreadableState.value) return true
        val loaded = persistence.load() ?: return false
        state.value = loaded.warm()
        unreadableState.value = false
        offerKeptCopyNotice()
        true
    }

    /**
     * Applies [change] to the library and queues its writes; returns what it did, or null when [change] gave none. A
     * change that changes nothing (the same tags again) writes nothing.
     */
    fun update(change: (TagLibrary) -> TagChange?): TagChange? = synchronized(this) {
        if (unreadableState.value) return null
        val c = change(state.value) ?: return null
        if (c.library !== state.value) {
            // The lookup indexes are built here, on the caller's thread (never the main one: see edit), not by the first screen to read.
            state.value = c.library.warm()
            if (c.ops.isNotEmpty()) {
                val number = newestWrite.incrementAndGet()
                writer.execute { write(c.ops, number) }
            }
        }
        c
    }

    /**
     * [update] on a background thread: what the screens call, so a bulk edit or a big library never costs a frame. It runs
     * even when the screen that asked has gone meanwhile (a tap is never lost to a closing sheet).
     */
    suspend fun edit(change: (TagLibrary) -> TagChange?): TagChange? = withContext(NonCancellable + Dispatchers.Default) { update(change) }

    /**
     * Takes an earlier change back ([TagChange.undo]) as reverse operations on the library as it is now, so whatever
     * happened since (a rename, a photo that moved to another id) stays. Null when there was nothing left to undo.
     */
    fun undo(u: TagUndo): TagChange? = update { it.undo(u) }

    /** The user has seen that a damaged tags file was set aside: the notice goes, for good. */
    fun dismissKeptCopy() {
        update { it.setKeptCopy(false) }
    }

    /** A tag with this name (the one that has it, when there is one); null when [name] cannot name a tag. */
    fun create(name: String, colour: Int = 0): Tag? = update { it.create(name, colour) }?.tag

    /**
     * Moves what is kept for each [changes] old file to its new one (a converted copy, and Undo). The answer says whether the
     * caller may go on to send the original to Trash ([RemapResult.canTrashOriginal]): only when the tags are on disk (or
     * there was nothing to move). Call it off the main thread.
     */
    fun remap(changes: List<TagIdChange>): RemapResult {
        if (unreadableState.value) return RemapResult.Refused
        val moved = update { it.remap(changes) }?.ops?.count { it is TagOp.PutFile } ?: 0
        if (moved == 0) return RemapResult.Moved(0)
        return if (flush() && !notOnDisk) RemapResult.Moved(moved) else RemapResult.NotSaved(moved)
    }

    /**
     * Brings the tags in line with one full read of the library and Trash ([TagLibrary.reconcile]); true when something
     * changed. [mounted]: the external volumes that read saw (null when unknown).
     */
    fun reconcile(live: List<MediaItem>, trashed: List<MediaItem>, deleted: Map<Long, FilePrint> = emptyMap(), mounted: Set<String>? = null): Boolean {
        if (unreadableState.value) return false
        val now = clock()
        val base = state.value
        // Worked out outside the lock; only a change that landed meanwhile makes it run again inside.
        val next = base.reconcile(live, trashed, now, deleted, mounted) ?: return false
        update { if (it === base) next else it.reconcile(live, trashed, now, deleted, mounted) }
        return true
    }

    /** Waits until every queued write is on disk; false after [seconds] without it. */
    fun flush(seconds: Long = FLUSH_SECONDS): Boolean {
        val done = CountDownLatch(1)
        writer.execute { done.countDown() }
        return done.await(seconds, TimeUnit.SECONDS)
    }

    /**
     * On the writer thread. While [notOnDisk] a write is a full rewrite of the library as it is now (it holds these ops too), and
     * only the newest queued write does that: the older ones are covered by it, so N quick taps are one rewrite, not N. When the
     * rewrite fails the small write is still tried, it may work where the big one did not (the store stays in this mode though:
     * only a full rewrite that worked says everything is on disk).
     */
    private fun write(ops: List<TagOp>, number: Int) {
        if (notOnDisk) {
            if (number != newestWrite.get()) return
            if (!rewriteAll()) applyOps(ops)
            noteKeptCopy()
            return
        }
        if (applyOps(ops)) return
        rewriteAll()
        noteKeptCopy()
    }

    /** True when [ops] are on disk; a notice written with them drops the kept-copy marker. */
    private fun applyOps(ops: List<TagOp>): Boolean = try {
        persistence.apply(ops)
        if (ops.any { it is TagOp.SetKeptCopy }) persistence.clearKeptCopy()
        true
    } catch (e: Exception) {
        Log.w(TAG, "write: ${ops.size} changes could not be written", e)
        false
    }

    /**
     * A write that failed may have found the file damaged and had it set aside (the new file then got the whole library
     * from [rewriteAll]); the user is told, like at start. Only asked after a failure.
     */
    private fun noteKeptCopy() {
        if (persistence.keptCopy()) update { it.setKeptCopy(true) }
    }

    /** True when the whole library, as it is now, is on disk. */
    private fun rewriteAll(): Boolean {
        val library = state.value
        return try {
            persistence.rewrite(library)
            notOnDisk = false
            if (library.keptCopy) persistence.clearKeptCopy()
            true
        } catch (e: Exception) {
            notOnDisk = true
            Log.e(TAG, "write: the tags database cannot be written; tags stay in memory until it can", e)
            false
        }
    }

    companion object {
        private const val TAG = "TagStore"
        private const val FLUSH_SECONDS = 10L

        /** A busy or briefly locked file is tried this often, this far apart, before the store gives up and says so. */
        private const val LOAD_ATTEMPTS = 3
        private const val RETRY_PAUSE_MS = 300L

        @Volatile private var instance: TagStore? = null

        /** The one store of the app. The first call opens the database and reads it: not on the main thread. */
        fun get(context: Context): TagStore = instance ?: synchronized(this) {
            instance ?: TagStore(
                SqliteTagPersistence(context),
                Executors.newSingleThreadExecutor { r -> Thread(r, "tag-store").apply { isDaemon = true } },
            ).also { instance = it }
        }

        /** The store when something already opened it, else null (never opens the database). */
        fun peek(): TagStore? = instance
    }
}

/**
 * [TagPersistence] on `tags.db` in the app's database folder. A damaged file is moved aside as `tags.db.bak` (never
 * deleted: it holds the user's work) and a new one is started. A file from a newer version of the app is read as it is
 * and never rebuilt.
 */
class SqliteTagPersistence(context: Context) : TagPersistence {
    private val app = context.applicationContext

    private val helper = object : SQLiteOpenHelper(app, NAME, null, TagsSql.VERSION, DatabaseErrorHandler { db -> keepAside(db) }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) = TagsSql.statementsFor(0, TagsSql.VERSION).forEach(db::execSQL)

        // The steps and the name merge run in the helper's transaction with foreign keys on, chosen from the columns the file
        // really has (TagsUpgrade). Anything that fails except one refused rename propagates: the transaction rolls back, the
        // file stays as it was and the next start tries again.
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = TagsUpgrade.run(AndroidUpgradeDb(db), oldVersion, newVersion)

        // A file from a newer app is not opened: letting the helper lower its version would make a later upgrade run steps
        // that already ran (and fail), and this app does not know what the newer one stored. The open fails, load() says
        // null, and the store stays unreadable and writes nothing (TagsSql.openVerdict).
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            throw SQLiteException("tags.db is version $oldVersion, from a newer ${AppInfo.NAME} than this one ($newVersion): not opened")
        }
    }

    /**
     * Moves a damaged file aside ([TagFiles.keepAside]): never deleted, a backup never overwritten; when no name is free or the
     * move fails, the file stays where it is, the open fails again, and the tags show as unreadable with nothing written.
     * When it is moved, the next open starts a new file and the store tells the user ([keptCopy]).
     */
    private fun keepAside(db: SQLiteDatabase) {
        val path = db.path
        // The handler can be called for a database that never finished opening: only an open one is closed.
        if (db.isOpen) runCatching { db.close() }
        val suffix = TagFiles.keepAside(File(path))
        if (suffix == null) {
            Log.e(TAG, "keepAside: the tags database is damaged and could not be moved aside; it is left as it is")
            return
        }
        Log.w(TAG, "keepAside: the tags database was damaged; kept as tags.db$suffix and started again")
    }

    /** The marker [TagFiles.keepAside] leaves survives a restart, so the notice is told even if the app died first. */
    override fun keptCopy(): Boolean = TagFiles.hasMarker(app.getDatabasePath(NAME))

    override fun clearKeptCopy() = TagFiles.clearMarker(app.getDatabasePath(NAME))

    @Synchronized
    override fun load(): TagLibrary? = try {
        val db = helper.writableDatabase
        val tags = db.rawQuery(TagsSql.LOAD[0], null).use { c ->
            buildList { while (c.moveToNext()) add(Tag(c.getLong(0), c.getString(1), c.getInt(2))) }
        }
        val prints = db.rawQuery(TagsSql.LOAD[1], null).use { c ->
            buildList { while (c.moveToNext()) add(PrintRow(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getLong(4), c.getLong(5))) }
        }
        val links = db.rawQuery(TagsSql.LOAD[2], null).use { c ->
            buildList { while (c.moveToNext()) add(LinkRow(c.getLong(0), c.getLong(1))) }
        }
        val ratings = db.rawQuery(TagsSql.LOAD[3], null).use { c ->
            buildList { while (c.moveToNext()) add(RatingRow(c.getLong(0), c.getInt(1), c.getInt(2))) }
        }
        val meta = db.rawQuery(TagsSql.LOAD[4], null).use { c ->
            buildList { while (c.moveToNext()) add(MetaRow(c.getString(0), c.getString(1))) }
        }
        TagsSql.assemble(TagRows(tags, prints, links, ratings, meta))
    } catch (e: Exception) {
        Log.e(TAG, "load: the tags database could not be read", e)
        null
    }

    @Synchronized
    override fun apply(ops: List<TagOp>) = transaction { db -> for (op in ops) run(db, TagsSql.render(op)) }

    @Synchronized
    override fun rewrite(library: TagLibrary) = transaction { db -> run(db, TagsSql.rewrite(library)) }

    private inline fun transaction(block: (SQLiteDatabase) -> Unit) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun run(db: SQLiteDatabase, statements: List<Stmt>) {
        for (s in statements) db.execSQL(s.sql, s.args.toTypedArray())
    }

    private companion object {
        const val TAG = "TagStore"
        const val NAME = "tags.db"
    }
}

/** [UpgradeDb] on the helper's open database: a constraint failure becomes a [ConstraintViolation], nothing else is caught. */
private class AndroidUpgradeDb(private val db: SQLiteDatabase) : UpgradeDb {
    override fun columns(table: String): Set<String> = db.rawQuery("PRAGMA table_info($table)", null).use { c ->
        val name = c.getColumnIndexOrThrow("name")
        buildSet { while (c.moveToNext()) add(c.getString(name)) }
    }

    override fun tagNames(): List<TagsSql.TagNameRow> = db.rawQuery(TagsSql.LOAD[0], null).use { c ->
        buildList { while (c.moveToNext()) add(TagsSql.TagNameRow(c.getLong(0), c.getString(1), c.getInt(2))) }
    }

    override fun check(sql: String) {
        db.rawQuery(sql, null).use { it.moveToFirst() }
    }

    override fun exec(stmt: Stmt) {
        try {
            if (stmt.args.isEmpty()) db.execSQL(stmt.sql) else db.execSQL(stmt.sql, stmt.args.toTypedArray())
        } catch (e: SQLiteConstraintException) {
            throw ConstraintViolation(e.message, e)
        }
    }
}
