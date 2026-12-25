package com.markfoundry.gallery.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat as AndroidMediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.domain.LocalUris
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.domain.PhotoDetails

/** What the info sheet knows about one item beyond MediaStore's columns. */
data class MediaDetails(
    val photo: PhotoDetails = PhotoDetails(),
    /** False without ACCESS_MEDIA_LOCATION: the system strips GPS from what the app reads, so the place is unknown. */
    val locationReadable: Boolean = true,
    /** Videos: frames per second and the video codec's MIME type, when the container says. */
    val frameRate: Float? = null,
    val codecMime: String? = null,
)

/** Reads EXIF (photos) and container metadata (videos). Never throws: an unreadable file gives empty details. */
object Exif {
    fun canReadLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun read(context: Context, item: MediaItem): MediaDetails {
        val located = canReadLocation(context)
        // The original (with GPS) needs the permission; without it the redacted file still has the camera data.
        val original = if (located) runCatching { MediaStore.setRequireOriginal(item.uri) }.getOrDefault(item.uri) else item.uri
        return if (item.isVideo) {
            val loc = location(context, original) ?: location(context, item.uri).takeIf { original != item.uri }
            val (fps, codec) = videoTrack(context, item.uri)
            MediaDetails(PhotoDetails(latitude = loc?.first, longitude = loc?.second), located, fps, codec)
        } else {
            val photo = exif(context, original) ?: exif(context, item.uri).takeIf { original != item.uri } ?: PhotoDetails()
            MediaDetails(photo, located)
        }
    }

    private fun exif(context: Context, uri: Uri): PhotoDetails? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val exif = ExifInterface(stream)
            PhotoDetails.fromExif { exif.getAttribute(it) }
        }
    }.getOrNull()

    private fun location(context: Context, uri: Uri): Pair<Double, Double>? {
        // The platform readers below fetch an http address by themselves: only a local one is ever handed to them.
        if (!LocalUris.isLocal(uri.scheme)) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            MediaFormat.iso6709(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun videoTrack(context: Context, uri: Uri): Pair<Float?, String?> {
        if (!LocalUris.isLocal(uri.scheme)) return null to null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).asSequence()
                .map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(AndroidMediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let { f -> frameRate(f) to f.getString(AndroidMediaFormat.KEY_MIME) }
                ?: (null to null)
        } catch (_: Exception) {
            null to null
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** KEY_FRAME_RATE is an int in some containers and a float in others. */
    private fun frameRate(f: AndroidMediaFormat): Float? {
        if (!f.containsKey(AndroidMediaFormat.KEY_FRAME_RATE)) return null
        return runCatching { f.getInteger(AndroidMediaFormat.KEY_FRAME_RATE).toFloat() }.getOrNull()
            ?: runCatching { f.getFloat(AndroidMediaFormat.KEY_FRAME_RATE) }.getOrNull()
    }
}
