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
        val collection = if (source.mime.startsWith("video/")) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(collection, source.mediaId)
        return app.contentResolver.openInputStream(if (original) MediaStore.setRequireOriginal(uri) else uri)
    }
}
