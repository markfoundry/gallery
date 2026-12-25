package com.markfoundry.gallery.ui.viewer

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.decodeOrNull
import com.markfoundry.gallery.domain.FormatSniffer
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.gallery.domain.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The info sheet's file line (design 5.10): "12.5 MP, 4080 x 3060, 3.4 MB, HEIC", ending in the real format name
 * ([FormatSupport.label]), "(animated)" when the header says so, and an honest note when the bytes, Android's type
 * and the file name disagree: "PNG (listed as JPEG)", "JPEG (named .png)".
 */
internal object FileFormatLine {
    fun of(width: Int, height: Int, sizeBytes: Long, mime: String, name: String?, isVideo: Boolean, sniffed: FormatSniffer.Sniffed?): String =
        listOfNotNull(
            if (!isVideo) MediaFormat.megapixels(width, height) else null,
            if (width > 0 && height > 0) "$width x $height" else null,
            if (sizeBytes > 0) MediaFormat.fileSize(sizeBytes) else null,
            format(mime, name, sniffed).ifEmpty { null },
        ).joinToString(", ")

    fun format(mime: String, name: String?, sniffed: FormatSniffer.Sniffed?): String {
        val listed = FormatSupport.of(mime, name)
        val real = sniffed?.format
        if (real != null && listed != null && !FormatSniffer.sameContainer(real, listed)) {
            return "${FormatSupport.label(real.mimes.first(), null, sniffed.animated)} (listed as ${listed.name})"
        }
        val label = FormatSupport.label(mime, name, sniffed?.animated)
        val named = FormatSupport.byExtension(name)
        val shown = real ?: listed
        return if (named != null && shown != null && !FormatSniffer.sameContainer(named, shown)) {
            "$label (named .${FormatSupport.extension(name)})"
        } else {
            label
        }
    }
}

/** The header of [item] as [FormatSniffer] reads it; null until read or when the file cannot be opened. */
@Composable
internal fun rememberSniffed(item: MediaItem): FormatSniffer.Sniffed? {
    val context = LocalContext.current
    val sniffed by produceState<FormatSniffer.Sniffed?>(null, item.id, item.modifiedSec) {
        value = withContext(Dispatchers.IO) { sniff(context, item) }
    }
    return sniffed
}

/** Reads at most [FormatSniffer.HEAD_BYTES] of the file and sniffs them. */
internal fun sniff(context: Context, item: MediaItem): FormatSniffer.Sniffed? = decodeOrNull {
    context.contentResolver.openInputStream(item.uri)?.use { input ->
        val head = ByteArray(FormatSniffer.HEAD_BYTES)
        var n = 0
        while (n < head.size) {
            val r = input.read(head, n, head.size - n)
            if (r < 0) break
            n += r
        }
        FormatSniffer.sniff(head.copyOf(n))
    }
}
