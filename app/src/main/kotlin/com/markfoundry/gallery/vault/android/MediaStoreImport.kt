package com.markfoundry.gallery.vault.android

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.ImportSource
import com.markfoundry.gallery.vault.LibraryWrite
import com.markfoundry.gallery.vault.LibraryWriter
import com.markfoundry.gallery.vault.NotPublishedException
import com.markfoundry.gallery.vault.OriginalsTrasher
import com.markfoundry.gallery.vault.SourceFingerprint
import com.markfoundry.gallery.vault.SpaceProbe
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.gallery.vault.confirmTrash
import com.markfoundry.gallery.vault.restorePath
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun ImportCandidate.contentUri(): Uri = ContentUris.withAppendedId(
    if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
    sourceId,
)

internal fun ImportCandidate.toMediaItem() = MediaItem(
    id = sourceId, isVideo = isVideo, mime = mime, name = name, takenMs = takenMs, dateSource = DateSource.UNKNOWN,
    sizeBytes = sizeBytes, width = width, height = height, durationMs = durationMs, bucket = album,
    relativePath = relativePath, favorite = favorite, modifiedSec = modifiedSec,
)

/** Reads originals through MediaStore, with location intact when the app may see it (setRequireOriginal). */
class MediaStoreImportSource(context: Context) : ImportSource {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    private val seesLocation: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun open(item: ImportCandidate): InputStream {
        val uri = item.contentUri().let { if (seesLocation) MediaStore.setRequireOriginal(it) else it }
        return resolver.openInputStream(uri) ?: throw IOException("cannot open ${item.name}")
    }

    /** Without ACCESS_MEDIA_LOCATION the system removes location from what we read. */
    override fun readsExactBytes(item: ImportCandidate): Boolean = seesLocation

    override fun fingerprint(item: ImportCandidate): SourceFingerprint? {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        val cols = arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.IS_TRASHED)
        return resolver.query(item.contentUri(), cols, args, null)?.use { c ->
            if (c.moveToFirst()) SourceFingerprint(c.getLong(0), c.getLong(1), inTrash = c.getInt(2) == 1) else null
        }
    }

    override fun thumbnail(item: ImportCandidate): ByteArray? = try {
        val bitmap = resolver.loadThumbnail(item.contentUri(), Size(THUMB_PX, THUMB_PX), null)
        ByteArrayOutputStream().also {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)
            bitmap.recycle()
        }.toByteArray()
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val THUMB_PX = 512
    }
}

/**
 * Sends originals to Trash through [MediaActions.trash] (direct write with media management, otherwise ONE
 * system dialog for the whole batch). MediaActions reports "done" even when the user cancels the dialog,
 * so success is decided by asking MediaStore which items are now trashed.
 */
class MediaStoreTrasher internal constructor(context: Context) : OriginalsTrasher {
    private val resolver = context.applicationContext.contentResolver
    internal var actions: MediaActions? = null

    @Volatile
    private var pending: CompletableDeferred<Unit>? = null

    internal fun onChanged() {
        pending?.complete(Unit)
    }

    override suspend fun trash(items: List<ImportCandidate>): Set<Long> {
        val act = actions
        val request: (suspend (List<ImportCandidate>) -> Unit)? = act?.let {
            { rest ->
                val done = CompletableDeferred<Unit>()
                pending = done
                try {
                    withContext(Dispatchers.Main) { act.trash(rest.map { it.toMediaItem() }) }
                    done.await()
                } finally {
                    pending = null
                }
            }
        }
        return confirmTrash(items, { withContext(Dispatchers.IO) { trashedNow(it) } }, request = request)
    }

    private fun trashedNow(items: List<ImportCandidate>): Set<Long> {
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
        return items.filterTo(HashSet()) { item ->
            resolver.query(item.contentUri(), arrayOf(MediaStore.MediaColumns.IS_TRASHED), args, null)?.use { c ->
                c.moveToFirst() && c.getInt(0) == 1
            } == true
        }.mapTo(HashSet()) { it.sourceId }
    }
}

/** A trasher wired to this screen's [MediaActions] (it needs an activity for the system dialog). */
@Composable
fun rememberVaultTrasher(): MediaStoreTrasher {
    val context = LocalContext.current
    val trasher = remember(context) { MediaStoreTrasher(context) }
    trasher.actions = rememberMediaActions(onChanged = trasher::onChanged)
    return trasher
}

/** Space the vault folder can still use, counting cache the system would clear for us. */
class VaultSpace(context: Context) : SpaceProbe {
    private val app = context.applicationContext

    override fun usableBytes(): Long {
        val dir = File(app.noBackupFilesDir, "vault").apply { mkdirs() }
        return try {
            val sm = app.getSystemService(StorageManager::class.java)
            sm.getAllocatableBytes(sm.getUuidForPath(dir))
        } catch (_: IOException) {
            dir.usableSpace
        }
    }
}

/**
 * [MediaStoreWriter]'s publish: throws [NotPublishedException] unless [clearPending] (the update that clears IS_PENDING)
 * changed the row. A publish that changes no row or throws leaves the item out of the library; throwing makes Move out
 * keep the vault copy.
 */
internal fun requirePublished(name: String, clearPending: () -> Int) {
    if (!LibraryCopies.published(clearPending)) throw NotPublishedException(name)
}

/** Writes moved-out items back into MediaStore, hidden (IS_PENDING) until verified. */
class MediaStoreWriter(context: Context) : LibraryWriter {
    private val resolver = context.applicationContext.contentResolver

    override fun begin(item: VaultItem): LibraryWrite {
        val collection = if (item.isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, restorePath(item))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            // Never an estimate (review 1225b, P2 4): only a date set in Photos or recorded by the camera.
            if (item.fileDateMs > 0) put(MediaStore.MediaColumns.DATE_TAKEN, item.fileDateMs)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("cannot create ${item.name}")
        return object : LibraryWrite {
            override fun open(): OutputStream {
                val pfd = resolver.openFileDescriptor(uri, "w") ?: throw IOException("cannot write ${item.name}")
                return object : FileOutputStream(pfd.fileDescriptor) {
                    override fun close() {
                        try {
                            fd.sync()
                        } finally {
                            super.close()
                            pfd.close()
                        }
                    }
                }
            }

            override fun readBack(): InputStream = resolver.openInputStream(uri) ?: throw IOException("cannot read back ${item.name}")

            override fun publish() = requirePublished(item.name) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }

            override fun discard() {
                runCatching { resolver.delete(uri, null, null) }
            }
        }
    }
}
