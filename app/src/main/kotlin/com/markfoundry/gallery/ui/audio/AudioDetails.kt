package com.markfoundry.gallery.ui.audio

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.domain.LocalUris
import com.markfoundry.gallery.ui.open.withoutThisApp

/** Fills what MediaStore (or an "Open with" Uri) did not say from the file's own tags. */
internal object AudioDetails {
    fun complete(context: Context, t: AudioTrack): AudioTrack {
        if (t.durationMs > 0 && t.bitrate > 0 && (t.artist != null || t.source == null)) return t
        // MediaMetadataRetriever fetches an http address by itself: only a local one is ever handed to it.
        if (!LocalUris.isLocal(t.uri.scheme)) return t
        val tags = decodeOrNull {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, t.uri)
                Tags(
                    title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
                    bitrate = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0,
                )
            } finally {
                runCatching { r.release() }
            }
        } ?: return t
        return t.copy(
            title = if (t.source != null) AudioText.title(tags.title, t.name) else t.title,
            artist = t.artist ?: AudioText.known(tags.artist),
            album = t.album ?: AudioText.known(tags.album),
            durationMs = t.durationMs.takeIf { it > 0 } ?: tags.durationMs,
            bitrate = t.bitrate.takeIf { it > 0 } ?: tags.bitrate,
        )
    }

    private class Tags(val title: String?, val artist: String?, val album: String?, val durationMs: Long, val bitrate: Int)
}

/** Hand-offs of an audio file to other apps (this app left out of the list). False when no app takes it. */
internal object AudioIntents {
    fun openWith(context: Context, t: AudioTrack): Boolean = start(
        context,
        Intent(Intent.ACTION_VIEW).setDataAndType(t.uri, t.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).withoutThisApp(context, "Open with"),
    )

    fun share(context: Context, t: AudioTrack): Boolean = start(
        context,
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(t.mime).putExtra(Intent.EXTRA_STREAM, t.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            "Share",
        ),
    )

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
