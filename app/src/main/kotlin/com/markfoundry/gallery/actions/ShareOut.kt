package com.markfoundry.gallery.actions

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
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
     * The chooser over [uris] of [mime]: one item is a plain send, several a multiple one. The read grant is a flag and a clip of every address: the
     * flag alone covers only the first address of a multiple send on some versions of Android, the clip covers each.
     */
    fun chooser(context: Context, uris: List<Uri>, mime: String, title: String?): Intent {
        val single = uris.size == 1
        val send = Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            if (single) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newUri(context.contentResolver, null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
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
