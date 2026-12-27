package com.markfoundry.gallery.backup

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.markfoundry.gallery.domain.BackupSource
import java.io.InputStream

/**
 * Opens a library file for a backup. Read only: the backup has no way to write, move or delete anything of the phone's.
 * With the location permission it asks for the original bytes (the system otherwise blanks the GPS of a photo it hands
 * out), so the copy is the file as the camera made it.
 */
class MediaStoreReader(context: Context) : SourceReader {
    private val app = context.applicationContext
    private val original = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun open(source: BackupSource): InputStream? {
        val uri = uriOf(source)
        return app.contentResolver.openInputStream(if (original) MediaStore.setRequireOriginal(uri) else uri)
    }

    companion object {
        /** The library address of [source] (also what its thumbnail is asked for by). */
        fun uriOf(source: BackupSource): android.net.Uri = ContentUris.withAppendedId(collectionOf(source), source.mediaId)

        private fun collectionOf(source: BackupSource) = when {
            // MediaStore left the row untyped: its id is only in the Files table (the library reads it from there too).
            source.untyped -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            source.mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
    }
}
