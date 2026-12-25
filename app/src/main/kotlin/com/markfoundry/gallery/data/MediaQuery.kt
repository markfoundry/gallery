package com.markfoundry.gallery.data

import android.database.Cursor
import android.database.MergeCursor
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore.Files.FileColumns
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.domain.FormatKind
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Which MediaStore rows are the library, in one place: the library index ([MediaStoreProvider]), [MediaSource] (the
 * Trash and plain reads) and the Cleanup scanner ([MediaStoreScanSource]) all read through [both], so a diff, a fetch
 * by id and a full read cover the same rows.
 *
 * Photos and videos are the rows MediaStore typed as such (MEDIA_TYPE_IMAGE, MEDIA_TYPE_VIDEO), plus rows it left
 * untyped (MEDIA_TYPE_NONE) whose MIME type is still an image or video one. Some Android versions and phone makers
 * leave HEIC, AVIF, JPEG XL, RAW, MKV, WebM and other files untyped. Stock Android 11 and later only ever show an app
 * the untyped rows it made itself (checked on API 35), so on those phones the untyped query finds nothing and costs
 * one index lookup on `media_type`. Untyped rows in hidden folders (a dot name, or a `.nomedia` file, see
 * [HiddenFolders]) stay out, as MediaStore keeps them out of its typed rows. Audio, documents and apps never match.
 */
object MediaQuery {
    private const val TYPE = FileColumns.MEDIA_TYPE
    private const val MIME = FileColumns.MIME_TYPE
    private const val PATH = FileColumns.RELATIVE_PATH
    private const val NAME = FileColumns.DISPLAY_NAME

    /** The rows MediaStore typed as photos and videos: main's query, unchanged. */
    const val TYPED = "$TYPE IN (${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})"

    /** Untyped rows with an image or video MIME type, outside dot folders and dot files. */
    const val UNTYPED = "$TYPE = ${FileColumns.MEDIA_TYPE_NONE} AND ($MIME LIKE 'image/%' OR $MIME LIKE 'video/%') AND " +
        "$PATH NOT LIKE '.%' AND $PATH NOT LIKE '%/.%' AND $NAME NOT LIKE '.%'"

    /**
     * The two halves, each with [extra] ANDed on. Two queries, not one: a single selection holding both halves (an
     * OR, or `IN (0, 1, 3)` with a test for 0) made MediaStore's answer several times slower on the emulator, with
     * 16,800 items (docs/PERFORMANCE.md).
     */
    fun selections(extra: String?): List<String> = listOf(TYPED, UNTYPED).map { if (extra == null) it else "($it) AND $extra" }

    /**
     * Runs [run] for both [selections] at once (the untyped half on a helper thread) and joins the cursors, typed rows
     * first. Null when either half has no cursor (a half-read library would look like deletions); an exception in
     * either half closes the other's cursor and is rethrown. With a [gate] that says no untyped row was seen lately,
     * only the typed half runs; a whole read ([extra] null) tells the gate how many untyped rows it found.
     */
    fun both(extra: String?, gate: UntypedGate? = null, run: (selection: String) -> Cursor?): Cursor? {
        val (typed, untyped) = selections(extra)
        if (gate != null && !gate.ask()) return run(typed)
        val abandoned = AtomicBoolean(false)
        val other = FutureTask { run(untyped)?.also { if (abandoned.get()) it.close() } }
        helper.execute(other)
        val a = try {
            run(typed)
        } catch (e: Throwable) {
            runCatching { other.get() }.getOrNull()?.close()
            throw e
        }
        val b = try {
            other.get()
        } catch (e: ExecutionException) {
            a?.close()
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            // Not waited for: the helper closes its cursor itself when it finishes after this.
            abandoned.set(true)
            a?.close()
            if (other.isDone) runCatching { other.get() }.getOrNull()?.close()
            Thread.currentThread().interrupt()
            throw e
        }
        if (a == null || b == null) {
            a?.close()
            b?.close()
            return null
        }
        if (extra == null) gate?.saw(b.count)
        return MergeCursor(arrayOf(a, b))
    }

    /** The library's untyped rows (not in the Trash): the index, plain reads and the Cleanup scanner share it. */
    val liveGate = UntypedGate(UNTYPED_RECHECK_MS) { SystemClock.elapsedRealtime() }

    /** The same for the Trash. */
    val trashGate = UntypedGate(UNTYPED_RECHECK_MS) { SystemClock.elapsedRealtime() }

    /** How long a read that found no untyped row is trusted: a new one shows up within this, or at the next start. */
    const val UNTYPED_RECHECK_MS = 60_000L

    private val helper = Executors.newCachedThreadPool { r -> Thread(r, "MediaQuery.untyped").apply { isDaemon = true } }

    /**
     * What a row of the library is: MediaStore's own type when it gave one, else the MIME type's family (the file
     * name's when the MIME type says nothing). Null for anything that is not a photo or a video: those rows are
     * dropped, never shown.
     */
    fun kind(mediaType: Int, mime: String?, name: String?): FormatKind? = when (mediaType) {
        FileColumns.MEDIA_TYPE_IMAGE -> FormatKind.IMAGE
        FileColumns.MEDIA_TYPE_VIDEO -> FormatKind.VIDEO
        FileColumns.MEDIA_TYPE_NONE -> FormatSupport.kindOf(mime, name)?.takeIf { it != FormatKind.AUDIO }
        else -> null
    }

    /** The MIME type the app uses for a row: MediaStore's, or the extension's when MediaStore's says nothing. */
    fun mime(mime: String?, name: String?): String = FormatSupport.mimeOf(mime, name)

    fun untyped(mediaType: Int): Boolean = mediaType == FileColumns.MEDIA_TYPE_NONE
}

/**
 * MediaStore's hidden-folder rule for the untyped rows [MediaQuery.UNTYPED] lets in: a file whose name, or any
 * folder above it, starts with a dot, or that sits in a folder (or below one) holding a `.nomedia` file. [exists] says
 * whether a path relative to the volume root exists; answers are kept for the life of this object (one read). A
 * folder that cannot be checked counts as hidden. The volume root itself is never checked.
 */
class HiddenFolders(private val exists: (String) -> Boolean) {
    private val folders = HashMap<String, Boolean>()

    fun isHidden(relativePath: String, name: String): Boolean {
        if (name.startsWith('.')) return true
        val parts = relativePath.split('/').filter { it.isNotEmpty() }
        if (parts.any { it.startsWith('.') }) return true
        for (depth in parts.size downTo 1) {
            val folder = parts.subList(0, depth).joinToString("/")
            val hidden = folders.getOrPut(folder) {
                try {
                    exists("$folder/.nomedia")
                } catch (_: Exception) {
                    true
                }
            }
            if (hidden) return true
        }
        return false
    }

    companion object {
        /** On the primary volume (the only one whose root an app can name without storage access). */
        fun primary(): HiddenFolders {
            val root = Environment.getExternalStorageDirectory()
            return HiddenFolders { File(root, it).exists() }
        }
    }
}

/**
 * Types the rows of one read for both readers ([MediaSource], [IndexRowReader]), so they agree on every row. After
 * [type], [isVideo], [mime], [untyped] and [hidden] describe that row; nothing is allocated for a typed row whose
 * MIME type is already clean (the common case), and equal MIME types share one string.
 */
internal class RowTyper(private val folders: HiddenFolders) {
    var isVideo = false
        private set
    var mime = ""
        private set
    var untyped = false
        private set
    var hidden = false
        private set
    private val mimes = HashMap<String, String>()

    fun type(mediaType: Int, rawMime: String?, name: String, relativePath: String) {
        val kind = MediaQuery.kind(mediaType, rawMime, name)
        isVideo = kind == FormatKind.VIDEO
        untyped = MediaQuery.untyped(mediaType)
        mime = if (rawMime != null && !FormatSupport.isVague(rawMime)) {
            mimes.getOrPut(rawMime) { MediaQuery.mime(rawMime, name).let { m -> mimes.getOrPut(m) { m } } }
        } else {
            MediaQuery.mime(rawMime, name).let { m -> mimes.getOrPut(m) { m } }
        }
        hidden = kind == null || (untyped && folders.isHidden(relativePath, name))
    }
}

/**
 * Whether the untyped query is worth running. MediaStore (a Mainline module from Android 11) shows an app no untyped
 * rows but its own, so on most phones that query finds nothing on every read, and it cost about 10 ms per reload on
 * the emulator (docs/PERFORMANCE.md). After a whole read found none it is asked again only once [recheckMs] has passed
 * (and in every new process); while any was found, every read asks, so none is ever dropped.
 */
class UntypedGate(private val recheckMs: Long, private val now: () -> Long) {
    @Volatile private var noneSince = SEEN

    fun ask(): Boolean = noneSince == SEEN || now() - noneSince >= recheckMs

    fun saw(rows: Int) {
        noneSince = if (rows > 0) SEEN else now()
    }

    private companion object {
        const val SEEN = Long.MIN_VALUE
    }
}
