package com.markfoundry.gallery.actions

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File

/**
 * The hand-off of photos and videos to Android's share sheet, for every screen that sends files: the phone's own items ([MediaActions.share]) and
 * the copies a send from the Cloud library made. One place, so each of them grants the read the same way.
 */
internal object ShareOut {
    /** The address another app reads a share copy at: the app's own file provider, which exposes only the cache's `share` folder. */
    fun uriOf(context: Context, copy: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)

    /** The type of a send of several items: "image" when all are photos, "video" when all are videos, else any. */
    fun mimeOf(videos: List<Boolean>): String = when {
        videos.none { it } -> "image/*"
        videos.all { it } -> "video/*"
        else -> "*/*"
    }

    /**
     * The address a share reads one of the phone's own files at: the original bytes when the app may read photo locations (the platform otherwise
     * hands out a copy with the location taken out, whatever "Remove location when sharing" says), else the address as it is.
     */
    fun readUri(context: Context, uri: Uri): Uri =
        readUri(context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED, uri, MediaStore::setRequireOriginal)

    /** The rule of [readUri] with no Android type: the [original] of [uri] only when photo locations may be read ([granted]). */
    fun <T> readUri(granted: Boolean, uri: T, original: (T) -> T): T = if (granted) original(uri) else uri

    /**
     * One clip that holds every one of [items]: the first makes it ([first]), each of the others is added ([add]). No Android type, so a test can
     * count what is in it.
     */
    fun <T, C> clipOf(items: List<T>, first: (T) -> C, add: (C, T) -> Unit): C = first(items[0]).also { clip -> items.drop(1).forEach { add(clip, it) } }

    /**
     * The chooser over [uris] of [mime]: one item is a plain send, several a multiple one. The read grant is the flag over the intent's clip, and
     * the clip names every address and, added through the resolver, every type (photos and a video). The platform would make the same clip from the stream extra when the activity starts; it is set here so the
     * grant does not rest on that.
     */
    fun chooser(context: Context, uris: List<Uri>, mime: String, title: String?): Intent {
        val single = uris.size == 1
        val send = Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            if (single) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = clipOf(uris, { ClipData.newUri(context.contentResolver, null, it) }) { clip, uri -> clip.addItem(context.contentResolver, ClipData.Item(uri)) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, title)
    }

    /** A second opinion on a share copy from the platform's own reader: no location in it. A format the platform cannot read for metadata passes. */
    fun platformSaysNoLocation(copy: File, isVideo: Boolean): Boolean = try {
        if (isVideo) {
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
}
