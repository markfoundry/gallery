package com.markfoundry.gallery.actions

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.vault.ImportCandidate
import com.markfoundry.gallery.vault.VaultInbox
import java.io.File

/**
 * Everything that changes or sends photos. With media management access the change happens straight
 * away; otherwise the system shows its own confirmation. Deleting always means "move to trash":
 * only [deletePermanently] removes a file for good.
 *
 * Get one with [rememberMediaActions] inside a composable.
 */
class MediaActions internal constructor(
    private val context: Context,
    private val launch: (IntentSender) -> Unit,
    private val changed: () -> Unit,
    private val openVault: () -> (() -> Unit)? = { null },
) {
    private val resolver = context.contentResolver

    fun trash(items: List<MediaItem>) = setTrashed(items, true)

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

    fun restore(items: List<MediaItem>) = setTrashed(items, false)

    fun setFavorite(items: List<MediaItem>, favorite: Boolean) {
        if (items.isEmpty()) return
        val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_FAVORITE, if (favorite) 1 else 0) }
        val rest = directWrite(items, v)
        if (rest.isEmpty()) changed() else launch(MediaStore.createFavoriteRequest(resolver, rest.map { it.uri }, favorite).intentSender)
    }

    /** Removes the files for good. Call only from the trash screen, after the user confirmed. */
    fun deletePermanently(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val rest = if (MediaManage.isGranted(context)) items.filterNot { tryDelete(it) } else items
        if (rest.isEmpty()) changed() else launch(MediaStore.createDeleteRequest(resolver, rest.map { it.uri }).intentSender)
    }

    /** Opens the system share sheet. With [stripLocation], JPEG copies without GPS are shared instead of the originals. */
    fun share(items: List<MediaItem>, stripLocation: Boolean) {
        if (items.isEmpty()) return
        val uris = ArrayList<Uri>(items.size)
        var stripped = 0
        for (item in items) {
            val copy = if (stripLocation && item.mime == "image/jpeg") withoutLocation(item) else null
            if (copy != null) stripped++
            uris += copy ?: item.uri
        }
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
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if (stripped > 0) {
            Toast.makeText(context, "Location removed from $stripped shared photo${if (stripped == 1) "" else "s"}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setTrashed(items: List<MediaItem>, trashed: Boolean) {
        if (items.isEmpty()) return
        val v = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        val rest = directWrite(items, v)
        if (rest.isEmpty()) changed() else launch(MediaStore.createTrashRequest(resolver, rest.map { it.uri }, trashed).intentSender)
    }

    /**
     * With media management access, try to write straight away. Returns the items that still need the
     * system dialog: all of them without access, and any the system refused even with access (files
     * other apps own can still throw a SecurityException on some devices).
     */
    private fun directWrite(items: List<MediaItem>, values: ContentValues): List<MediaItem> =
        if (!MediaManage.isGranted(context)) items else items.filterNot { tryUpdate(it, values) }

    private fun tryUpdate(item: MediaItem, values: ContentValues): Boolean = try {
        resolver.update(item.uri, values, null, null) > 0
    } catch (_: SecurityException) { // includes RecoverableSecurityException
        false
    }

    private fun tryDelete(item: MediaItem): Boolean = try {
        resolver.delete(item.uri, null, null) > 0
    } catch (_: SecurityException) {
        false
    }

    /** A cache copy of the photo with every GPS tag removed. Null when the copy fails: the caller shares the original. */
    private fun withoutLocation(item: MediaItem): Uri? = runCatching {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        val file = File(dir, "${item.id}-${item.name}")
        resolver.openInputStream(item.uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: return null
        ExifInterface(file).apply {
            for (tag in GPS_TAGS) setAttribute(tag, null)
            saveAttributes()
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()

    private companion object {
        val GPS_TAGS = listOf(
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION,
            ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_DEST_LATITUDE,
            ExifInterface.TAG_GPS_DEST_LONGITUDE,
        )
    }
}

/**
 * [onChanged] runs after a change finished (also after the user confirmed a system dialog). [onOpenVault] opens the
 * Vault screen for [MediaActions.moveToVault] (the shell navigates to `vault`); without it the items wait for the
 * user to open the Vault from Library.
 */
@Composable
fun rememberMediaActions(onChanged: () -> Unit, onOpenVault: (() -> Unit)? = null): MediaActions {
    val context = LocalContext.current
    val latest = rememberUpdatedState(onChanged)
    val openVault = rememberUpdatedState(onOpenVault)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        latest.value()
    }
    return remember(context) {
        MediaActions(
            context = context,
            launch = { launcher.launch(IntentSenderRequest.Builder(it).build()) },
            changed = { latest.value() },
            openVault = { openVault.value },
        )
    }
}
