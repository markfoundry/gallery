package com.markfoundry.gallery.ui.audio

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Audio.AudioColumns as A
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.domain.MediaFormat
import com.markfoundry.gallery.ui.components.formatDuration
import java.util.Locale

/**
 * One audio file: from MediaStore's audio collection (Utilities > Audio), or handed over by another app ("Open with",
 * [source] set, [id] negative). [bitrate] in bits per second, 0 when unknown.
 */
data class AudioTrack(
    val id: Long,
    val title: String,
    val name: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mime: String,
    val addedSec: Long,
    val artist: String? = null,
    val album: String? = null,
    val relativePath: String = "",
    val bitrate: Int = 0,
    val source: Uri? = null,
) {
    val uri: Uri get() = source ?: ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

/** MediaStore's audio collection, newest first. Needs READ_MEDIA_AUDIO on Android 13+ ([AudioAccess]). */
object AudioSource {
    val PROJECTION = arrayOf(
        A._ID, A.TITLE, A.DISPLAY_NAME, A.DURATION, A.SIZE, A.MIME_TYPE, A.DATE_ADDED, A.ARTIST, A.ALBUM, A.RELATIVE_PATH, A.BITRATE,
    )

    /** Every audio file, or null when MediaStore could not be read (never taken for "no audio"). */
    fun read(context: Context): List<AudioTrack>? = decodeOrNull {
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, PROJECTION, args(), null)?.use(::rows)
    }

    /** How many audio files there are (the Utilities row), or null when unknown. */
    fun count(context: Context): Int? = decodeOrNull {
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(A._ID), args(), null)?.use { it.count }
    }

    private fun args() = Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_EXCLUDE)
        putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${A.DATE_ADDED} DESC")
    }

    /** The rows of [c], newest first (tests read a fake cursor). */
    internal fun rows(c: Cursor): List<AudioTrack> {
        val iId = c.getColumnIndexOrThrow(A._ID)
        val iTitle = c.getColumnIndexOrThrow(A.TITLE)
        val iName = c.getColumnIndexOrThrow(A.DISPLAY_NAME)
        val iDur = c.getColumnIndexOrThrow(A.DURATION)
        val iSize = c.getColumnIndexOrThrow(A.SIZE)
        val iMime = c.getColumnIndexOrThrow(A.MIME_TYPE)
        val iAdded = c.getColumnIndexOrThrow(A.DATE_ADDED)
        val iArtist = c.getColumnIndexOrThrow(A.ARTIST)
        val iAlbum = c.getColumnIndexOrThrow(A.ALBUM)
        val iPath = c.getColumnIndexOrThrow(A.RELATIVE_PATH)
        val iRate = c.getColumnIndexOrThrow(A.BITRATE)
        val out = ArrayList<AudioTrack>()
        while (c.moveToNext()) {
            val name = c.getString(iName).orEmpty()
            out += AudioTrack(
                id = c.getLong(iId),
                title = AudioText.title(c.getString(iTitle), name),
                name = name,
                durationMs = c.getLong(iDur),
                sizeBytes = c.getLong(iSize),
                mime = FormatSupport.mimeOf(c.getString(iMime), name),
                addedSec = c.getLong(iAdded),
                artist = AudioText.known(c.getString(iArtist)),
                album = AudioText.known(c.getString(iAlbum)),
                relativePath = c.getString(iPath).orEmpty(),
                bitrate = c.getInt(iRate),
            )
        }
        out.sortWith(compareByDescending<AudioTrack> { it.addedSec }.thenByDescending { it.id })
        return out
    }
}

/** The words of the audio screens. */
object AudioText {
    /** MediaStore writes "<unknown>" for a missing artist or album. */
    fun known(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown>" }

    /** The tag's title, else the file name without its extension, else "Audio". */
    fun title(tag: String?, name: String): String =
        known(tag) ?: name.substringBeforeLast('.').ifEmpty { name }.ifEmpty { "Audio" }

    /** "3:42 · 4.1 MB · MP3": the list row's second line; unknown parts are left out. */
    fun row(t: AudioTrack): String = listOfNotNull(
        t.durationMs.takeIf { it > 0 }?.let(::formatDuration),
        t.sizeBytes.takeIf { it > 0 }?.let(MediaFormat::fileSize),
        FormatSupport.label(t.mime, t.name).ifEmpty { null },
    ).joinToString(" · ")

    /** "MP3 3:42": the format with the length. */
    fun formatLine(t: AudioTrack): String =
        listOfNotNull(FormatSupport.label(t.mime, t.name).ifEmpty { null }, t.durationMs.takeIf { it > 0 }?.let(::formatDuration)).joinToString(" ")

    /** "128 kbps", "1.4 Mbps"; null when unknown. */
    fun bitrate(bps: Int): String? = when {
        bps <= 0 -> null
        bps >= 1_000_000 -> "%.1f Mbps".format(Locale.US, bps / 1_000_000.0)
        else -> "${(bps + 500) / 1000} kbps"
    }

    /** The info sheet's rows (label to value): format, length, bit rate, size, artist, album, file, folder. */
    fun info(t: AudioTrack): List<Pair<String, String>> = listOfNotNull(
        FormatSupport.label(t.mime, t.name).ifEmpty { null }?.let { "Format" to it },
        t.durationMs.takeIf { it > 0 }?.let { "Length" to formatDuration(it) },
        bitrate(t.bitrate)?.let { "Bit rate" to it },
        t.sizeBytes.takeIf { it > 0 }?.let { "Size" to MediaFormat.fileSize(it) },
        t.artist?.let { "Artist" to it },
        t.album?.let { "Album" to it },
        t.name.takeIf { it.isNotEmpty() }?.let { "File" to it },
        t.relativePath.trimEnd('/').takeIf { it.isNotEmpty() }?.let { "Folder" to it },
    )
}

/**
 * Utilities > Audio's access (owner's rule: asked only when the user opens Audio, never at first start). Android 13+
 * needs READ_MEDIA_AUDIO; before that the storage permission the library already holds covers audio.
 */
object AudioAccess {
    enum class State { GRANTED, ASK, DENIED, DENIED_FOREVER }

    fun permission(sdk: Int): String = if (sdk >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"

    /**
     * [granted]: READ_MEDIA_AUDIO; [storageGranted]: READ_EXTERNAL_STORAGE; [asked]: this screen asked already;
     * [rationale]: Android would still show its dialog (`shouldShowRequestPermissionRationale`).
     */
    fun state(sdk: Int, granted: Boolean, storageGranted: Boolean, asked: Boolean, rationale: Boolean): State = when {
        sdk < 33 && storageGranted -> State.GRANTED
        sdk >= 33 && granted -> State.GRANTED
        !asked -> State.ASK
        rationale -> State.DENIED
        else -> State.DENIED_FOREVER
    }

    /** The Utilities row shows while audio cannot be listed yet (to ask) or when there is some; hidden at zero. */
    fun showRow(granted: Boolean, count: Int?): Boolean = if (!granted) true else (count ?: 0) > 0
}
