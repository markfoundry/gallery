package com.markfoundry.gallery.actions

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import com.markfoundry.gallery.icon.IconSwitchHold
import com.markfoundry.gallery.log.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.Saver
import com.markfoundry.gallery.freeup.FreeUp
import com.markfoundry.gallery.freeup.FreeUpTrashText
import com.markfoundry.gallery.freeup.InAppTrash
import com.markfoundry.gallery.freeup.freeUpRequests
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.VaultInbox
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Everything that changes or sends photos. With media management access the change happens straight
 * away; otherwise the system shows its own confirmation. Deleting always means "move to trash":
 * only [deletePermanently] removes a file for good.
 *
 * Share, Trash, Restore, favourites and permanent delete return at once and run off the main thread in chunks
 * ([ActionEngine]): more than 50 items show progress with Cancel in the shell's snackbar. Rotate, copy and move to a
 * folder are suspend functions that say how they went ([WriteResult]).
 *
 * Get one with [rememberMediaActions] inside a composable.
 */
class MediaActions internal constructor(
    private val context: Context,
    /** Shows the system's Trash, Restore, Favorites or Delete dialog (its answer comes back as [DialogAnswer.Kind.OTHER]). */
    private val launch: (IntentSender) -> Unit,
    /** Shows the system's write dialog (its answer comes back as [DialogAnswer.Kind.WRITE]): a launcher of its own, so no other dialog's answer can reach a write. */
    private val launchWrite: (IntentSender) -> Unit,
    private val changed: () -> Unit,
    private val openVault: () -> (() -> Unit)? = { null },
    private val status: () -> ActionStatus? = { ActionStatus.shared },
    /** True while a write dialog this app opened is up; saved with the screen, so an answer after a restart is known. */
    private val asking: MutableState<Boolean>? = null,
) : FolderFiles {
    private val resolver = context.contentResolver
    private val app = context.applicationContext

    private val canReadLocation: Boolean
        get() = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The original bytes when the app may read location (else the system hands out a copy without GPS). */
    private fun readUri(item: MediaItem): Uri = ShareOut.readUri(context, item.uri)

    private val engine = ActionEngine(
        port = Store(),
        ui = Screen(),
        scope = SCOPE,
        io = Dispatchers.IO,
        main = Dispatchers.Main.immediate,
        preparer = { SharePreparer(Sharing(), File(app.cacheDir, SHARE_DIR)) },
    )

    /**
     * Moves [items] to Trash. The Job (null for no items) ends once the direct writes are done and any system request was sent, before the
     * user answers it: what moved is read from MediaStore afterwards, never from the Job.
     */
    fun trash(items: List<MediaItem>): Job? = engine.run(BulkKind.TRASH, items, marking = { InAppTrash.sent(app) })

    /**
     * [trash] for Free up space's own requests: their time is not kept as another feature's ([InAppTrash]), so a late Allow of one
     * is still its own. Every other trash goes through [trash].
     */
    internal fun trashForFreeUp(items: List<MediaItem>): Job? = engine.run(BulkKind.TRASH, items)

    /**
     * "Move to Vault" (design 5.32): hands [items] to the Vault and opens it. After the PIN the Vault copies,
     * encrypts and checks every item, and only then sends the verified originals to Trash in one batch through
     * [trash]: straight away with media management access, otherwise with one system dialog. Until the shell
     * opens the Vault from here (`rememberMediaActions(onOpenVault = ...)`), the items wait a few minutes for the
     * Vault to be opened from Utilities or the end of Photos, and a toast says so.
     */
    fun moveToVault(items: List<MediaItem>) {
        if (items.isEmpty()) return
        VaultInbox.shared.offer(items.map(ImportCandidate::from))
        val open = openVault()
        if (open != null) {
            open()
        } else {
            val n = items.size
            Toast.makeText(context, "Open the Vault from Utilities to finish moving $n item${if (n == 1) "" else "s"}", Toast.LENGTH_LONG).show()
        }
    }

    /** Takes [items] out of Trash; the Job as for [trash]. */
    fun restore(items: List<MediaItem>): Job? = engine.run(BulkKind.RESTORE, items)

    fun setFavorite(items: List<MediaItem>, favorite: Boolean) {
        engine.run(if (favorite) BulkKind.FAVORITE else BulkKind.UNFAVORITE, items)
    }

    /**
     * Removes the files for good. Call only from the trash screen, or after the user confirmed. [onlyStillTrashed]: the Trash
     * screen's list can be older than the Trash (Restore all just ran), so only what is still in the Trash when this runs goes;
     * [onDeleting] then gets those items (before any is deleted), and only they go on the recently-deleted list. [onStopped]: the end is
     * told as "Deleted X of Y" (some were left out or it stopped), so the screen does not say its own count.
     */
    fun deletePermanently(
        items: List<MediaItem>,
        onlyStillTrashed: Boolean = false,
        onStopped: () -> Unit = {},
        onDeleting: (List<MediaItem>) -> Unit = {},
    ): Job? {
        // albums3: albums of the user's own drop these at their next reconcile instead of after the grace.
        if (!onlyStillTrashed) OrganizeStores.recentlyDeleted.add(items.map { it.id })
        return engine.run(BulkKind.DELETE, items, onlyStillTrashed = onlyStillTrashed, onStopped = onStopped) { going ->
            if (onlyStillTrashed) OrganizeStores.recentlyDeleted.add(going.map { it.id })
            onDeleting(going)
        }
    }

    /**
     * Opens the system share sheet once every item is ready. With [stripLocation], items that hold a location are
     * shared as copies without it ([SharePreparer], [LocationStrip]); any item whose location could not be removed
     * goes out as it is and the user reads "Location kept on N items".
     */
    fun share(items: List<MediaItem>, stripLocation: Boolean) {
        // Preparing the copies (location removed) can take a while, and the sheet opens from this activity when it is done: the icon
        // switch waits for that (docs/ICON.md).
        val hold = IconSwitchHold.take("share")
        val job = engine.run(BulkKind.SHARE, items, stripLocation)
        if (job == null) hold.release() else job.invokeOnCompletion { hold.release() }
    }

    /**
     * Rotates by a quarter turn ([degrees] = 90 right, -90 left) and keeps the file's format and size class
     * ([RotateEngine]): a JPEG changes its EXIF orientation, a HEIC its `irot` property, both in place after a check on
     * a temp copy; PNG, WebP and a HEIC the reader cannot take are saved as a rotated copy in the same format. Never
     * a JPEG unless the user asks for one ([rotateAsJpegCopy]).
     */
    suspend fun rotate(item: MediaItem, degrees: Int): WriteResult = rotateOutcome(item, degrees).result

    /**
     * [rotate] with the words the screen says, and the offer of a copy when nothing that keeps the format worked. One
     * rotate runs at a time for the whole app ([ROTATE_FLIGHT]): a tap while one is working is told so, and a double tap
     * is one turn. The rotate runs on the app's scope, so a photo being written is finished (or put back) even when the
     * viewer is closed mid-way. A photo dated only by its file's last change keeps that date after a turn in place.
     * Never throws.
     */
    suspend fun rotateOutcome(item: MediaItem, degrees: Int): RotateOutcome = rotating(item) { rotateEngine(it).rotateOutcome(item, degrees) }

    /** The JPEG copy of a rotate, after the user said yes to a [RotateText.OfferKind.JPEG_COPY] offer. */
    suspend fun rotateAsJpegCopy(item: MediaItem, degrees: Int): RotateOutcome = rotating(item) { rotateEngine(it).rotateAsJpegCopy(item, degrees) }

    /** The re-encoded HEIC copy of a rotate, after the user said yes to a [RotateText.OfferKind.HEIC_COPY] offer. */
    suspend fun rotateAsHeicCopy(item: MediaItem, degrees: Int): RotateOutcome = rotating(item) { rotateEngine(it).rotateAsHeicCopy(item, degrees) }

    /** [block] gets the port of this one rotate, so the folder a copy landed in ([Rotating.landed]) goes with its outcome (blurfix2). */
    private suspend fun rotating(item: MediaItem, block: suspend (Rotating) -> RotateOutcome): RotateOutcome =
        ROTATE_FLIGHT.run {
            val port = Rotating()
            // The photo is locked from the turn to the follow-up of a kept backup (an earlier Replace original), so no other write slips in
            // between and a later replace still keeps the camera original (OriginalWrites.writeInPlace).
            originals.writeInPlace(item, refused = { RotateOutcome(WriteResult.FAILED, RotateText.unsettled()) }) { block(port) }.landedIn(port.landed).also { out ->
                RotateRules.dateToKeep(out.result, item)?.let { ms ->
                    runCatching { DateOverrideStore.get(app).set(listOf(item to ms), estimated = setOf(item.id)) }
                        .onFailure { Log.w(TAG, "rotating: could not keep the date of ${item.id}", it) }
                }
            }
        } ?: RotateOutcome(WriteResult.CANCELLED, RotateText.stillRotating())

    private fun rotateEngine(port: Rotating = Rotating()) = RotateEngine(port) { where, e -> Log.w(TAG, "rotate: $where", e) }

    /**
     * Copies the file into [folder] (a relative path such as "Pictures/Trips/"), location included when readable. The
     * copy carries only a date the user set or the camera recorded ([fileDateMs]), never an estimate.
     */
    suspend fun copyTo(item: MediaItem, folder: String): WriteResult = IconSwitchHold.during("copy to folder") {
        withContext(Dispatchers.IO) { if (copyInto(item, folder)) WriteResult.DONE else WriteResult.FAILED }
    }

    private fun copyInto(item: MediaItem, folder: String): Boolean {
        val temp = File(app.cacheDir, "copy-${System.nanoTime()}")
        try {
            val copied = runCatching { resolver.openInputStream(readUri(item))?.use { input -> temp.outputStream().use { input.copyTo(it) } } != null }.getOrDefault(false)
            val into = if (MediaFolders.anyType(folder)) FILES else collectionOf(item)
            return copied && LibraryCopies.insert(app, into, item.name, item.mime, listOf(folder), item.fileDateMs, temp) != null
        } finally {
            temp.delete()
        }
    }

    // albums3: selection mode's "Move to folder..." and "Copy to folder..." (design 5.6) for many items at once.

    /**
     * Moves ([move]) or copies every item into [folder], skipping those already there, then refreshes the library.
     * A move goes straight through with media management, else after ONE system dialog for all of them; not for
     * Download/ or Documents/ (see [moveTo]). A copy needs no dialog: the copies are the app's own. [stop] (checked
     * between items) cancels; [progress] counts.
     */
    override suspend fun transferAll(items: List<MediaItem>, folder: String, move: Boolean, stop: () -> Boolean, progress: (Int) -> Unit): FolderOutcome =
        IconSwitchHold.during("move or copy to folder") {
            val transfer = FolderTransfer(Folders(), Dispatchers.IO)
            val outcome = if (move) transfer.move(items, folder, stop, progress) else transfer.copy(items, folder, stop, progress)
            withContext(Dispatchers.Main.immediate) { changed() }
            outcome
        }

    /** MediaStore for [FolderTransfer]. */
    private inner class Folders : FolderPort {
        override val canManage: Boolean get() = MediaManage.isGranted(context)

        override fun move(item: MediaItem, folder: String): Boolean = setFolder(item, folder)

        override fun copy(item: MediaItem, folder: String): Boolean = copyInto(item, folder)

        override suspend fun allowWrites(items: List<MediaItem>): Boolean = askWrite(items) == true

        override suspend fun askWrites(items: List<MediaItem>): Boolean? = askWrite(items)
    }

    /**
     * Moves the file into [folder]; the system refuses folders that do not suit the media type, before it touches
     * the file. Not offered for Download/ or Documents/ ([MediaFolders]): moving a photo there through the Files
     * table moved the file but left its row behind (seen on the emulator).
     */
    suspend fun moveTo(item: MediaItem, folder: String): WriteResult = IconSwitchHold.during("move to folder") {
        withWriteAccess(item) { if (setFolder(item, folder)) WriteResult.DONE else WriteResult.FAILED }
    }

    private fun setFolder(item: MediaItem, folder: String): Boolean {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, folder) }
        return resolver.update(item.uri, values, null, null) > 0
    }

    /**
     * "Replace original" (editor), "Write to the file" (dates) and "Remove location" (owner request 12-25): originals
     * overwritten in place behind a checked backup, with the same access rules as [rotate] (straight through with
     * media management, else the system's write dialog).
     */
    val originals: OriginalWrites by lazy { OriginalWrites(app, Gate()) }

    /** Write access and the system dialog for [OriginalWrites]. */
    private inner class Gate : WriteGate {
        override val canManage: Boolean get() = MediaManage.isGranted(context)

        override suspend fun ask(items: List<MediaItem>): Boolean? = askWrite(items)

        override fun changed() = this@MediaActions.changed()
    }

    private val others = OtherAnswers()

    /**
     * How many Trash, Restore, Favorites or Delete dialogs this launched have been answered: a caller that waits on a Trash or Restore dialog reads it
     * to know the answer came. A write dialog's answer is not counted ([OtherAnswers]).
     */
    val answered: Int get() = others.count

    /** How many Trash, Restore, Favorites or delete requests could not be shown at all (no dialog opened): a caller that waits on one ends at once. */
    @Volatile
    var unasked: Int = 0
        private set

    /**
     * Called (on the main thread) after a Trash, Restore, Favorites or Delete dialog this launched is answered, never after a write dialog: a Trash
     * request of a conversion that gave up waiting settles on it.
     */
    @Volatile
    var onAnswered: (() -> Unit)? = null

    /** Any system dialog this launched answered, through the launcher of [kind]. */
    internal fun onSystemResult(ok: Boolean, kind: DialogAnswer.Kind) {
        // Only a Trash, Restore, Favorites or Delete answer counts for their waits: a write answered while one of them is open must not end it.
        val endsAWait = others.record(kind)
        // The wait may have been started by another MediaActions (the screen was recreated while Android was asking): the answer is the process's.
        val delivered = DIALOG.answer(ok, kind)
        ActionText.lostAnswer(delivered, asked = asking?.value == true, allowed = ok)?.let { text ->
            status()?.message(text) ?: Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
        // Only a write dialog's answer ends "a write dialog is up": a Trash dialog answering must not clear it for a write dialog still showing.
        if (kind == DialogAnswer.Kind.WRITE) asking?.value = false
        changed()
        if (endsAWait) onAnswered?.invoke()
    }

    /**
     * Runs [write] directly when allowed, else after the system's write dialog ([WriteAccess]). A SecurityException means
     * "ask". With [direct] the write is tried first even without media management, so a grant the user gave a moment ago
     * is used again and no second dialog comes.
     */
    private suspend fun withWriteAccess(item: MediaItem, direct: Boolean = false, write: suspend () -> WriteResult): WriteResult =
        WriteAccess.run(tryDirect = direct || MediaManage.isGranted(context), ask = { askWrite(listOf(item)) }, write = write)

    /**
     * One system write dialog for all of [items]: true when allowed, false when not, null when it could not be asked
     * (the request could not be made, too many items for one call, or the dialog would not open).
     */
    private suspend fun askWrite(items: List<MediaItem>): Boolean? {
        val request = runCatching { MediaStore.createWriteRequest(resolver, items.map { it.uri }) }.getOrNull() ?: return null
        // The wait opens only once the dialog showed: a launch that fails must not answer an earlier write dialog still up with "no".
        return DIALOG.ask(Dispatchers.Main.immediate, launch = { launchWrite(request.intentSender) }, shown = { asking?.value = true })
    }

    private fun collectionOf(item: MediaItem): Uri =
        if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    /** Direct MediaStore writes for [ActionEngine]. */
    private inner class Store : LibraryPort {
        override val canManage: Boolean get() = MediaManage.isGranted(context)

        override fun setTrashed(item: MediaItem, trashed: Boolean) = update(item, MediaStore.MediaColumns.IS_TRASHED, trashed)

        override fun setFavorite(item: MediaItem, favorite: Boolean) = update(item, MediaStore.MediaColumns.IS_FAVORITE, favorite)

        override fun delete(item: MediaItem): Boolean = resolver.delete(item.uri, null, null) > 0

        // The row goes only while it is in the Trash: MediaStore checks it in the same delete.
        override fun deleteIfTrashed(item: MediaItem): Boolean = resolver.delete(item.uri, "${MediaStore.MediaColumns.IS_TRASHED} = 1", null) > 0

        /**
         * Only [items]' own rows, [TRASH_READ_CHUNK] ids a query, in the Trash only (`MATCH_ONLY`), through the Files table whose ids
         * the Trash screen's items have: a read per chunk of a long delete stays small. A failed read is not an empty Trash.
         */
        override fun stillTrashed(items: List<MediaItem>): Set<Long> {
            val out = HashSet<Long>()
            for (chunk in items.map { it.id }.distinct().chunked(TRASH_READ_CHUNK)) {
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} IN (${chunk.joinToString(",") { "?" }})")
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, chunk.map { it.toString() }.toTypedArray())
                }
                val cursor = try {
                    resolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), arrayOf(MediaStore.MediaColumns._ID), args, null)
                } catch (e: RuntimeException) {
                    throw java.io.IOException("the Trash could not be read", e)
                } ?: throw java.io.IOException("the Trash could not be read")
                cursor.use { c -> while (c.moveToNext()) out += c.getLong(0) }
            }
            return out
        }

        /** The same read for the favourites among [items]' rows (a turn of a big Favourites change is counted by it). */
        override fun nowFavorite(items: List<MediaItem>): Set<Long> {
            val out = HashSet<Long>()
            for (chunk in items.map { it.id }.distinct().chunked(TRASH_READ_CHUNK)) {
                val ids = chunk.joinToString(",") { "?" }
                val cursor = resolver.query(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns._ID} IN ($ids) AND ${MediaStore.MediaColumns.IS_FAVORITE} = 1",
                    chunk.map { it.toString() }.toTypedArray(),
                    null,
                ) ?: throw java.io.IOException("the favourites could not be read")
                cursor.use { c -> while (c.moveToNext()) out += c.getLong(0) }
            }
            return out
        }

        private fun update(item: MediaItem, column: String, on: Boolean): Boolean =
            resolver.update(item.uri, ContentValues().apply { put(column, if (on) 1 else 0) }, null, null) > 0
    }

    /** The system dialogs, the progress snackbar and the share sheet for [ActionEngine]. */
    private inner class Screen : ActionUi {
        override fun request(kind: BulkKind, items: List<MediaItem>) {
            val uris = items.map { it.uri }
            val sent = runCatching {
                val pending = when (kind) {
                    BulkKind.TRASH -> MediaStore.createTrashRequest(resolver, uris, true)
                    BulkKind.RESTORE -> MediaStore.createTrashRequest(resolver, uris, false)
                    BulkKind.FAVORITE -> MediaStore.createFavoriteRequest(resolver, uris, true)
                    BulkKind.UNFAVORITE -> MediaStore.createFavoriteRequest(resolver, uris, false)
                    BulkKind.DELETE -> MediaStore.createDeleteRequest(resolver, uris)
                    BulkKind.SHARE -> error("share needs no request")
                }
                launch(pending.intentSender)
            }
            // No dialog could open (the screen went, or too many items for one request): nothing changed, and the
            // user is told so instead of nothing happening.
            if (sent.isFailure) {
                unasked++
                ProcessDialogs.UNASKED.incrementAndGet()
                Log.w(TAG, "request: could not ask for ${kind.name} of ${items.size} items", sent.exceptionOrNull())
                changed()
                say(ActionText.couldNotAsk(kind))
            }
        }

        override suspend fun ask(kind: BulkKind, items: List<MediaItem>): Boolean {
            // The process's counts: the answer may reach another MediaActions when the screen is recreated while Android asks.
            val answers = ProcessDialogs.ANSWERED.get()
            val unshown = ProcessDialogs.UNASKED.get()
            withContext(Dispatchers.Main.immediate) { request(kind, items) }
            return withTimeoutOrNull(DialogAnswer.TIMEOUT_MS) {
                while (ProcessDialogs.ANSWERED.get() == answers && ProcessDialogs.UNASKED.get() == unshown) delay(ANSWER_POLL_MS)
                ProcessDialogs.UNASKED.get() == unshown
            } ?: false
        }

        override fun changed() = this@MediaActions.changed()

        override fun progress(progress: ActionProgress?) {
            status()?.progress(progress)
        }

        override fun trashUnreadable() = say(ActionText.TRASH_UNREADABLE)

        override fun trashUnreadable(done: List<MediaItem>, total: Int) = say(ActionText.trashUnreadableAfter(done.size, total))

        override fun stopped(kind: BulkKind, done: List<MediaItem>, total: Int) {
            val text = ActionText.stopped(kind, done.size, total) ?: return
            val undo: (() -> Unit)? = when (kind) {
                BulkKind.TRASH -> ({ restore(done) })
                BulkKind.RESTORE -> ({ trash(done) })
                else -> null
            }
            val host = status()
            if (host != null && undo != null && done.isNotEmpty()) host.message(text, ActionStatus.UNDO, undo) else say(text)
        }

        /** One line in the shell's snackbar, or a toast when there is none. */
        private fun say(text: String) {
            status()?.message(text) ?: Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }

        override fun share(prepared: List<Prepared>) {
            val uris = prepared.map { p -> p.copy?.let { ShareOut.uriOf(context, it) } ?: p.item.uri }
            val note = ShareText.note(prepared)
            runCatching { context.startActivity(ShareOut.chooser(context, uris, ShareOut.mimeOf(prepared.map { it.item.isVideo }), note)) }
                .onFailure { Log.w(TAG, "share: no share sheet", it) }
            // A toast shows over the share sheet, where a snackbar would be hidden.
            if (note != null) Toast.makeText(context, note, Toast.LENGTH_LONG).show()
        }
    }

    /** MediaStore and the cache for [SharePreparer]. */
    private inner class Sharing : SharePort {
        override val canReadLocation: Boolean get() = this@MediaActions.canReadLocation

        override fun open(item: MediaItem): OpenSource? = resolver.openFileDescriptor(readUri(item), "r")?.let(::PfdSource)

        override fun copy(item: MediaItem, to: File): Boolean =
            resolver.openInputStream(readUri(item))?.use { input -> to.outputStream().use { input.copyTo(it, 256 * 1024) } } != null

        override fun platformSaysNoLocation(item: MediaItem, copy: File): Boolean = ShareOut.platformSaysNoLocation(copy, item.isVideo)

        override fun freeBytes(): Long = app.cacheDir.usableSpace
    }

    /** MediaStore, the cache, ExifInterface and the decoders for [RotateEngine]. */
    private inner class Rotating : RotatePort {
        override val canReadLocation: Boolean get() = this@MediaActions.canReadLocation

        override fun open(item: MediaItem): OpenSource? = runCatching { resolver.openFileDescriptor(readUri(item), "r")?.let(::PfdSource) }.getOrNull()

        override fun copyToTemp(item: MediaItem): File? {
            val temp = File(app.cacheDir, "rotate-${System.nanoTime()}.${item.name.substringAfterLast('.', "tmp").take(8)}")
            val ok = runCatching { resolver.openInputStream(readUri(item))?.use { input -> temp.outputStream().use { input.copyTo(it) } } != null }.getOrDefault(false)
            return if (ok) temp else temp.delete().let { null }
        }

        override fun platformOrientation(file: File): Int? =
            runCatching { ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrNull()

        /** [PatchWrite] on the original: it checks what it reads whole before writing, and puts back what it wrote if a write fails. */
        override suspend fun writePatches(item: MediaItem, patches: List<HeifRotate.Patch>, snapshotSize: Long): WriteResult = withWriteAccess(item, direct = true) {
            resolver.openFileDescriptor(item.uri, "rw")?.use { pfd ->
                val input = FileInputStream(pfd.fileDescriptor).channel
                val output = FileOutputStream(pfd.fileDescriptor).channel
                PatchWrite.apply(ChannelIo(input, output), patches, snapshotSize)
            } ?: WriteResult.FAILED
        }

        private val journal by lazy { RotateJournal(File(app.noBackupFilesDir, "rotate-journal")) }

        override fun journalBegin(item: MediaItem, snapshotSize: Long, patches: List<HeifRotate.Patch>) =
            journal.begin(RotateJournal.Entry(item.uri.toString(), snapshotSize, patches))

        override fun journalEnd(item: MediaItem) = journal.end(item.uri.toString())

        override fun journalPending(item: MediaItem): RotateJournal.Entry? = journal.pending(item.uri.toString())

        override fun addOrientation(file: File, orientation: Int): Boolean = runCatching {
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            true
        }.getOrDefault(false)

        override fun saveCopy(item: MediaItem, file: File): Boolean = saveCopyAs(item, file, "image/jpeg", "jpg")

        /** Where the last rotated copy landed (the folder MediaStore stored), for the note when it is not a blurred folder. */
        var landed: String? = null

        /**
         * The copy goes next to the original, on the same storage volume (a photo on an SD card gets its copy there); when
         * that volume refuses it, or the volume cannot be told (a file another app handed over), on the phone's own storage.
         */
        override fun saveCopyAs(item: MediaItem, file: File, mime: String, extension: String): Boolean {
            landed = null
            val name = "${item.name.substringBeforeLast('.')}_rotated.$extension"
            val folders = listOf(item.relativePath, "Pictures/")
            val own = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val volume = runCatching {
                resolver.query(item.uri, arrayOf(MediaStore.MediaColumns.VOLUME_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            val beside = volume?.takeIf { it != MediaStore.VOLUME_EXTERNAL_PRIMARY }?.let { runCatching { MediaStore.Images.Media.getContentUri(it) }.getOrNull() }
            // ONE landing path: the folder MediaStore stored for the copy, read back, whichever volume took it.
            val copy = beside?.let { LibraryCopies.insertAt(app, it, name, mime, folders, item.fileDateMs, file) }
                ?: LibraryCopies.insertAt(app, own, name, mime, folders, item.fileDateMs, file)
                ?: return false
            landed = copy.path
            return true
        }

        override fun decodeBudget(): Long = DecodeBudget.forTotalMemory(Saver.totalMemory(app))

        override fun decodeProbe(file: File): DecodeProbe? = RotateEncoders.probe(file)

        override fun encoder(item: MediaItem, degrees: Int, format: ReencodeFormat): RotateEncoder? =
            RotateEncoders.create(app, item, degrees, format, canReadLocation)

        override fun reencodedCopy(item: MediaItem, degrees: Int): Boolean {
            val encoder = encoder(item, degrees, ReencodeFormat.JPEG) ?: return false
            return encoder.use {
                val file = it.encode(JPEG_COPY_QUALITY) ?: return@use false
                try {
                    saveCopyAs(item, file, "image/jpeg", "jpg")
                } finally {
                    file.delete()
                }
            }
        }
    }

    private companion object {
        const val TAG = "MediaActions"

        /** How often a request sent in turns ([ActionUi.ask]) looks whether Android answered it. */
        const val ANSWER_POLL_MS = 200L

        /** Ids in one Trash read of a delete ([LibraryPort.stillTrashed]): one query, well under SQLite's argument limit. */
        const val TRASH_READ_CHUNK = 500
        const val SHARE_DIR = "share"
        const val JPEG_COPY_QUALITY = 95

        /** One rotate at a time over the whole app, on the app's scope (see [rotateOutcome]). */
        val ROTATE_FLIGHT by lazy { RotateFlight(SCOPE, Dispatchers.IO) }
        val FILES: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        /** The write dialog's answer, one for the process: see [DialogAnswer]. */
        private val DIALOG = DialogAnswer()

        /** Bulk actions outlive the screen that started them (trash from the viewer, then close it). */
        val SCOPE = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e(TAG, "SCOPE: action failed", e) },
        )
    }
}

/**
 * [MediaActions.answered] and [MediaActions.unasked] of every MediaActions of the process: a wait that outlives its screen (the
 * activity recreated while Android asked) still sees the answer, which the new screen's launcher receives.
 */
internal object ProcessDialogs {
    val ANSWERED = AtomicInteger()
    val UNASKED = AtomicInteger()
}

/**
 * The answers that end a wait on a Trash, Restore, Favorites or Delete dialog ([DialogAnswer.Kind.OTHER]): one [MediaActions]' own [count], and
 * [process] ([ProcessDialogs.ANSWERED]) for waits that outlive their screen. A write dialog's answer goes to the write that asked ([DialogAnswer])
 * and is not counted here, so a write answered while a Trash, Restore or Delete wait is open never ends that wait early.
 */
internal class OtherAnswers(private val process: AtomicInteger = ProcessDialogs.ANSWERED) {
    private val own = AtomicInteger()

    val count: Int get() = own.get()

    /** True (and counted) when the answer that came back through the launcher of [kind] ends such a wait. */
    fun record(kind: DialogAnswer.Kind): Boolean {
        if (kind != DialogAnswer.Kind.OTHER) return false
        own.incrementAndGet()
        process.incrementAndGet()
        return true
    }
}

/**
 * [onChanged] runs after a change finished (also after the user confirmed a system dialog). [onOpenVault] opens the
 * Vault screen for [MediaActions.moveToVault] (the shell navigates to `vault`); without it the items wait for the
 * user to open the Vault from Utilities. [messages]: the shell's snackbar host, where long actions show progress with
 * Cancel; actions made without one use the shell's.
 */
@Composable
fun rememberMediaActions(onChanged: () -> Unit, onOpenVault: (() -> Unit)? = null, messages: SnackbarHostState? = null): MediaActions {
    val context = LocalContext.current
    val latest = rememberUpdatedState(onChanged)
    val openVault = rememberUpdatedState(onOpenVault)
    val own = messages?.let { rememberSharedActionStatus(it) }
    val status = rememberUpdatedState(own)
    val holder = remember { arrayOfNulls<MediaActions>(1) }
    val asking = rememberSaveable { mutableStateOf(false) }
    // One launcher per kind of dialog (the answer carries no id, but it comes back through the launcher that showed it): a Trash dialog still open
    // when a write dialog opens can never hand its answer to the write (DialogAnswer).
    val writeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        val actions = holder[0]
        if (actions != null) actions.onSystemResult(it.resultCode == Activity.RESULT_OK, DialogAnswer.Kind.WRITE) else latest.value()
    }
    val otherLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        val actions = holder[0]
        if (actions != null) actions.onSystemResult(it.resultCode == Activity.RESULT_OK, DialogAnswer.Kind.OTHER) else latest.value()
    }
    val actions = remember(context) {
        MediaActions(
            context = context,
            launch = { otherLauncher.launch(IntentSenderRequest.Builder(it).build()) },
            launchWrite = { writeLauncher.launch(IntentSenderRequest.Builder(it).build()) },
            changed = { latest.value() },
            openVault = { openVault.value },
            status = { status.value ?: ActionStatus.shared },
            asking = asking,
        ).also { holder[0] = it }
    }
    // The shell's (the one with the snackbar host): it outlives every screen, so an Undo shown after a screen closed
    // writes through it; and at start it puts right a replace the app died in (OriginalWrites.recoverOnce).
    if (messages != null) {
        DisposableEffect(actions) {
            ShellActions.current = actions
            onDispose { if (ShellActions.current === actions) ShellActions.current = null }
        }
        LaunchedEffect(actions) { actions.originals.recoverOnce() }
        // Free up space settles what a kill left (design 3.3) from MediaStore and, once a process, takes out of Trash any photo that
        // changed while it was moved (it has no checked copy, and Android deletes Trash after 30 days whether or not the Free up screen
        // is ever opened again), with a line that says why a moment before Android's dialog.
        val startScope = rememberCoroutineScope()
        LaunchedEffect(actions) {
            val freeUp = FreeUp.service(context)
            // Photos the settle filed as maybe moved to Trash after they changed: said, in the put back's line when there is one (a
            // second line would take its place), and never put back.
            var changedThenTrashed = 0
            var endsSec = 0L
            val offered = freeUp.recoverAtStart(filed = { n, ends -> changedThenTrashed = n; endsSec = ends }) { n ->
                val status = ActionStatus.shared ?: return@recoverAtStart false
                // The settle can outlast this shell (Back, or a screen recreated): a shell that is gone shows nothing, and the next offers.
                if (!startScope.isActive) return@recoverAtStart false
                status.message(FreeUpTrashText.atStart(n, changedThenTrashed, endsSec, System.currentTimeMillis()))
                // A moment later, so the line is read first; if the screen closes before, or the put back cannot run, the next start offers again.
                freeUp.putBackAtStart(startScope, actions.freeUpRequests())
                true
            }
            if (offered == 0 && changedThenTrashed > 0 && startScope.isActive) {
                ActionStatus.shared?.message(FreeUpTrashText.atStart(0, changedThenTrashed, endsSec, System.currentTimeMillis()))
            }
        }
        // A process that stays alive for days still drops each kept original an hour after it was made (it holds the photo's location).
        val sweeper = rememberCoroutineScope()
        LifecycleResumeEffect(actions) {
            sweeper.launch { actions.originals.sweepExpired() }
            onPauseOrDispose { }
        }
    }
    return actions
}
