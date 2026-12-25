package com.markfoundry.gallery.actions

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.edit.DecodeBudget
import com.markfoundry.gallery.edit.Saver
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.VaultInbox
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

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
    private val launch: (IntentSender) -> Unit,
    private val changed: () -> Unit,
    private val openVault: () -> (() -> Unit)? = { null },
    private val status: () -> ActionStatus? = { ActionStatus.shared },
    /** True while a write dialog this app opened is up; saved with the screen, so an answer after a restart is known. */
    private val asking: MutableState<Boolean>? = null,
) {
    private val resolver = context.contentResolver
    private val app = context.applicationContext
    private var waiting: CompletableDeferred<Boolean>? = null

    private val canReadLocation: Boolean
        get() = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** The original bytes when the app may read location (else the system hands out a copy without GPS). */
    private fun readUri(item: MediaItem): Uri = if (canReadLocation) MediaStore.setRequireOriginal(item.uri) else item.uri

    private val engine = ActionEngine(
        port = Store(),
        ui = Screen(),
        scope = SCOPE,
        io = Dispatchers.IO,
        main = Dispatchers.Main.immediate,
        preparer = { SharePreparer(Sharing(), File(app.cacheDir, SHARE_DIR)) },
    )

    fun trash(items: List<MediaItem>) {
        engine.run(BulkKind.TRASH, items)
    }

    /**
     * "Move to Vault" (design 5.32): hands [items] to the Vault and opens it. After the PIN the Vault copies,
     * encrypts and checks every item, and only then sends the verified originals to Trash in one batch through
     * [trash]: straight away with media management access, otherwise with one system dialog. Until the shell
     * opens the Vault from here (`rememberMediaActions(onOpenVault = ...)`), the items wait a few minutes for the
     * Vault to be opened from Library, and a toast says so.
     */
    fun moveToVault(items: List<MediaItem>) {
        if (items.isEmpty()) return
        VaultInbox.shared.offer(items.map(ImportCandidate::from))
        val open = openVault()
        if (open != null) {
            open()
        } else {
            val n = items.size
            Toast.makeText(context, "Open the Vault from Library to finish moving $n item${if (n == 1) "" else "s"}", Toast.LENGTH_LONG).show()
        }
    }

    fun restore(items: List<MediaItem>) {
        engine.run(BulkKind.RESTORE, items)
    }

    fun setFavorite(items: List<MediaItem>, favorite: Boolean) {
        engine.run(if (favorite) BulkKind.FAVORITE else BulkKind.UNFAVORITE, items)
    }

    /** Removes the files for good. Call only from the trash screen, or after the user confirmed. */
    fun deletePermanently(items: List<MediaItem>) {
        // albums3: albums of the user's own drop these at their next reconcile instead of after the grace.
        OrganizeStores.recentlyDeleted.add(items.map { it.id })
        engine.run(BulkKind.DELETE, items)
    }

    /**
     * Opens the system share sheet once every item is ready. With [stripLocation], items that hold a location are
     * shared as copies without it ([SharePreparer], [LocationStrip]); any item whose location could not be removed
     * goes out as it is and the user reads "Location kept on N items".
     */
    fun share(items: List<MediaItem>, stripLocation: Boolean) {
        engine.run(BulkKind.SHARE, items, stripLocation)
    }

    /**
     * Rotates by a quarter turn ([degrees] = 90 right, -90 left). A JPEG keeps its pixels: only the EXIF orientation
     * of the original changes, verified on a temp copy first ([RotateEngine]). Anything else is saved as a rotated
     * JPEG copy next to it ([WriteResult.COPIED]).
     */
    suspend fun rotate(item: MediaItem, degrees: Int): WriteResult = withContext(Dispatchers.IO) { RotateEngine(Rotating()).rotate(item, degrees) }

    /** [rotate] that also says where a rotated copy landed ([RotatedAt.copyPath], null unless the result is [WriteResult.COPIED]). */
    suspend fun rotateNoting(item: MediaItem, degrees: Int): RotatedAt = withContext(Dispatchers.IO) {
        val port = Rotating()
        val result = RotateEngine(port).rotate(item, degrees)
        RotatedAt(result, port.landed.takeIf { result == WriteResult.COPIED })
    }

    /**
     * Copies the file into [folder] (a relative path such as "Pictures/Trips/"), location included when readable. The
     * copy carries only a date the user set or the camera recorded ([fileDateMs]), never an estimate.
     */
    suspend fun copyTo(item: MediaItem, folder: String): WriteResult = withContext(Dispatchers.IO) {
        if (copyInto(item, folder)) WriteResult.DONE else WriteResult.FAILED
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
    suspend fun transferAll(items: List<MediaItem>, folder: String, move: Boolean, stop: () -> Boolean, progress: (Int) -> Unit): FolderOutcome {
        val transfer = FolderTransfer(Folders(), Dispatchers.IO)
        val outcome = if (move) transfer.move(items, folder, stop, progress) else transfer.copy(items, folder, stop, progress)
        withContext(Dispatchers.Main.immediate) { changed() }
        return outcome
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
    suspend fun moveTo(item: MediaItem, folder: String): WriteResult = withWriteAccess(item) {
        if (setFolder(item, folder)) WriteResult.DONE else WriteResult.FAILED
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

    /** Any system dialog this launched answered. */
    internal fun onSystemResult(ok: Boolean) {
        ActionText.lostAnswer(waiting = waiting != null, asked = asking?.value == true, allowed = ok)?.let { text ->
            status()?.message(text) ?: Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
        asking?.value = false
        waiting?.complete(ok)
        waiting = null
        changed()
    }

    /** Runs [write] directly when allowed, else after the system's write dialog. A SecurityException means "ask". */
    private suspend fun withWriteAccess(item: MediaItem, write: suspend () -> WriteResult): WriteResult {
        if (MediaManage.isGranted(context)) {
            val direct = runCatching { withContext(Dispatchers.IO) { write() } }
            direct.getOrNull()?.let { return it }
            if (direct.exceptionOrNull() !is SecurityException) return WriteResult.FAILED
        }
        val allowed = askWrite(listOf(item)) ?: return WriteResult.FAILED
        if (!allowed) return WriteResult.CANCELLED
        return runCatching { withContext(Dispatchers.IO) { write() } }.getOrDefault(WriteResult.FAILED)
    }

    /**
     * One system write dialog for all of [items]: true when allowed, false when not, null when it could not be asked
     * (the request could not be made, too many items for one call, or the dialog would not open).
     */
    private suspend fun askWrite(items: List<MediaItem>): Boolean? {
        val request = runCatching { MediaStore.createWriteRequest(resolver, items.map { it.uri }) }.getOrNull() ?: return null
        val answer = CompletableDeferred<Boolean>()
        val shown = withContext(Dispatchers.Main.immediate) {
            waiting?.complete(false)
            waiting = answer
            runCatching { launch(request.intentSender) }.isSuccess.also { ok ->
                if (ok) asking?.value = true else waiting = null
            }
        }
        return if (shown) answer.await() else null
    }

    private fun collectionOf(item: MediaItem): Uri =
        if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    /** Direct MediaStore writes for [ActionEngine]. */
    private inner class Store : LibraryPort {
        override val canManage: Boolean get() = MediaManage.isGranted(context)

        override fun setTrashed(item: MediaItem, trashed: Boolean) = update(item, MediaStore.MediaColumns.IS_TRASHED, trashed)

        override fun setFavorite(item: MediaItem, favorite: Boolean) = update(item, MediaStore.MediaColumns.IS_FAVORITE, favorite)

        override fun delete(item: MediaItem): Boolean = resolver.delete(item.uri, null, null) > 0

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
                Log.w(TAG, "request: could not ask for ${kind.name} of ${items.size} items", sent.exceptionOrNull())
                changed()
                say(ActionText.couldNotAsk(kind))
            }
        }

        override fun changed() = this@MediaActions.changed()

        override fun progress(progress: ActionProgress?) {
            status()?.progress(progress)
        }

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
            val uris = ArrayList<Uri>(prepared.size)
            for (p in prepared) {
                val copy = p.copy
                uris += if (copy != null) FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy) else p.item.uri
            }
            val items = prepared.map { it.item }
            val single = uris.size == 1
            val mime = when {
                items.all { !it.isVideo } -> "image/*"
                items.all { it.isVideo } -> "video/*"
                else -> "*/*"
            }
            val send = Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime
                if (single) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val note = ShareText.note(prepared)
            runCatching { context.startActivity(Intent.createChooser(send, note).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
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

        override fun platformSaysNoLocation(item: MediaItem, copy: File): Boolean = try {
            if (item.isVideo) {
                MediaMetadataRetriever().run {
                    try {
                        setDataSource(copy.path)
                        extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) == null
                    } finally {
                        release()
                    }
                }
            } else {
                ExifInterface(copy).latLong == null
            }
        } catch (_: Exception) {
            // A format the platform cannot read for metadata (GIF): LocationStrip's own reading stands.
            true
        }

        override fun freeBytes(): Long = app.cacheDir.usableSpace
    }

    /** MediaStore, the cache and ExifInterface for [RotateEngine]. */
    private inner class Rotating : RotatePort {
        override val canReadLocation: Boolean get() = this@MediaActions.canReadLocation

        override fun open(item: MediaItem): OpenSource? = runCatching { resolver.openFileDescriptor(readUri(item), "r")?.let(::PfdSource) }.getOrNull()

        override fun copyToTemp(item: MediaItem): File? {
            val temp = File(app.cacheDir, "rotate-${System.nanoTime()}.jpg")
            val ok = runCatching { resolver.openInputStream(readUri(item))?.use { input -> temp.outputStream().use { input.copyTo(it) } } != null }.getOrDefault(false)
            return if (ok) temp else temp.delete().let { null }
        }

        override fun platformOrientation(file: File): Int? =
            runCatching { ExifInterface(file).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrNull()

        override suspend fun writeInPlace(item: MediaItem, offset: Long, expected: ByteArray, bytes: ByteArray): WriteResult = withWriteAccess(item) {
            resolver.openFileDescriptor(item.uri, "rw")?.use { pfd ->
                val now = ByteBuffer.allocate(expected.size)
                FileInputStream(pfd.fileDescriptor).channel.use { it.read(now, offset) }
                // The file changed since it was checked: write nothing.
                if (!now.array().contentEquals(expected)) return@use WriteResult.FAILED
                val wrote = FileOutputStream(pfd.fileDescriptor).channel.use { it.write(ByteBuffer.wrap(bytes), offset) }
                if (wrote != bytes.size) return@use WriteResult.FAILED
                pfd.fileDescriptor.sync()
                WriteResult.DONE
            } ?: WriteResult.FAILED
        }

        override fun addOrientation(file: File, orientation: Int): Boolean = runCatching {
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            true
        }.getOrDefault(false)

        /** Where the last rotated copy landed (the folder MediaStore stored). */
        var landed: String? = null

        override fun saveCopy(item: MediaItem, file: File): Boolean = insertRotated(item, file)

        private fun insertRotated(item: MediaItem, file: File): Boolean {
            val copy = LibraryCopies.insertAt(app, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, rotatedName(item), "image/jpeg", listOf(item.relativePath, "Pictures/"), item.fileDateMs, file) ?: return false
            landed = copy.path
            return true
        }

        override fun reencodedCopy(item: MediaItem, degrees: Int): Boolean {
            val temp = File(app.cacheDir, "rotate-${System.nanoTime()}.jpg")
            return try {
                val budget = DecodeBudget.forTotalMemory(Saver.totalMemory(app))
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, item.uri)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val long = max(info.size.width, info.size.height)
                    var sample = if (long > MAX_COPY_PX) (long + MAX_COPY_PX - 1) / MAX_COPY_PX else 1
                    // The decode plus the turned copy must fit the budget too (review P1 #9).
                    while (2L * (info.size.width / sample) * (info.size.height / sample) > budget) sample++
                    decoder.setTargetSampleSize(sample)
                }
                val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
                FileOutputStream(temp).use { turned.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                insertRotated(item, temp)
            } catch (e: Throwable) {
                // Out of memory included: the original is untouched, the screen says it could not rotate.
                Log.w(TAG, "reencodedCopy: ${item.id} (${item.mime})", e)
                false
            } finally {
                temp.delete()
            }
        }

        private fun rotatedName(item: MediaItem) = "${item.name.substringBeforeLast('.')}_rotated.jpg"
    }

    private companion object {
        const val TAG = "MediaActions"
        const val SHARE_DIR = "share"
        const val MAX_COPY_PX = 8192
        val FILES: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        /** Bulk actions outlive the screen that started them (trash from the viewer, then close it). */
        val SCOPE = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e(TAG, "SCOPE: action failed", e) },
        )
    }
}

/**
 * [onChanged] runs after a change finished (also after the user confirmed a system dialog). [onOpenVault] opens the
 * Vault screen for [MediaActions.moveToVault] (the shell navigates to `vault`); without it the items wait for the
 * user to open the Vault from Library. [messages]: the shell's snackbar host, where long actions show progress with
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
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        val actions = holder[0]
        if (actions != null) actions.onSystemResult(it.resultCode == Activity.RESULT_OK) else latest.value()
    }
    val actions = remember(context) {
        MediaActions(
            context = context,
            launch = { launcher.launch(IntentSenderRequest.Builder(it).build()) },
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
    }
    return actions
}
