package com.markfoundry.gallery.ui.open

import com.markfoundry.gallery.domain.FormatKind
import com.markfoundry.gallery.domain.FormatSupport
import java.util.Locale

/** One thing another app asked the app to show: its Uri and the MIME type the intent gave for it (null: none). */
data class Incoming(val uri: String, val mime: String?)

/**
 * What "Open with", a share and a picker request ask for, worked out from the intent's plain values (strings in, so
 * every rule is testable on the JVM; [OpenWithActivity] and [PickActivity] read the Intent).
 */
object OpenRequests {
    private const val VIEW = "android.intent.action.VIEW"
    private const val SEND = "android.intent.action.SEND"
    private const val SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"

    // Any volume but the internal one: the library reads the external volumes (the phone's and a card's).
    private val libraryPath = Regex("""^content://media/(?!(?i:internal)/)[^/]+/(images|video)/media/(\d+)$""")
    private val filesPath = Regex("""^content://media/(?!(?i:internal)/)[^/]+/file/(\d+)$""")
    private val documentPath = Regex("""^content://com\.android\.providers\.media\.documents/document/(image|video)(?::|%3A)(\d+)$""", RegexOption.IGNORE_CASE)

    /**
     * The Uris of an intent, in order and without repeats: VIEW's data; SEND's and SEND_MULTIPLE's streams, then
     * their clip data (which carries the read grants). Only `content:` and `file:` Uris. The intent's type goes with
     * a single VIEW or SEND item when it names one exact type; a wildcard or a SEND_MULTIPLE type says nothing per item.
     */
    fun items(action: String?, data: String?, type: String?, streams: List<String>, clip: List<String>): List<Incoming> {
        val uris = when (action) {
            VIEW -> listOfNotNull(data)
            SEND, SEND_MULTIPLE -> streams + clip
            else -> emptyList()
        }.filter(::openable).distinct()
        val exact = type?.takeIf { action != SEND_MULTIPLE && uris.size == 1 && !FormatSupport.isVague(it) }?.let(FormatSupport::normalize)
        return uris.map { Incoming(it, exact) }
    }

    private fun openable(uri: String): Boolean {
        val scheme = uri.substringBefore(':', "").lowercase(Locale.ROOT)
        return scheme == "content" || scheme == "file"
    }

    /**
     * The MediaStore id of a photo or video Uri (`content://media/<volume>/images/media/42`, `.../video/media/42`,
     * `.../file/42`, or the documents provider's `image:42`), which is what "Open in" needs to find the item in the library;
     * null for anything else (the photo picker, other apps' files, audio).
     */
    fun mediaStoreId(uri: String): Long? =
        libraryPath.find(uri)?.groupValues?.get(2)?.toLongOrNull()
            ?: filesPath.find(uri)?.groupValues?.get(1)?.toLongOrNull()
            ?: documentPath.find(uri)?.groupValues?.get(2)?.toLongOrNull()

    /**
     * The MIME type to show an item with: the intent's when it is exact, else the provider's, else the one the file
     * name implies, else the one its header implies ([sniffed]); null when nothing says.
     */
    fun mime(intentType: String?, providerType: String?, name: String?, sniffed: String?): String? =
        listOf(intentType, providerType).firstOrNull { it != null && !FormatSupport.isVague(it) }?.let(FormatSupport::normalize)
            ?: FormatSupport.byExtension(name)?.mimes?.first()
            ?: sniffed

    /**
     * What a picker request (GET_CONTENT or PICK) may be answered with: photos, videos or both, from its type
     * (an image or video wildcard, `video/mp4`, `vnd.android.cursor.dir/image`) and EXTRA_MIME_TYPES; both when neither narrows it.
     */
    fun pickKinds(type: String?, extraMimes: List<String>): Set<FormatKind> {
        val asked = extraMimes.ifEmpty { listOfNotNull(type) }.map { it.lowercase(Locale.ROOT) }
        val kinds = asked.mapNotNull { t ->
            when {
                t.startsWith("image/") || t == "vnd.android.cursor.dir/image" -> setOf(FormatKind.IMAGE)
                t.startsWith("video/") || t == "vnd.android.cursor.dir/video" -> setOf(FormatKind.VIDEO)
                t == "*/*" || t == "*" -> setOf(FormatKind.IMAGE, FormatKind.VIDEO)
                else -> null
            }
        }.flatten().toSet()
        return kinds.ifEmpty { setOf(FormatKind.IMAGE, FormatKind.VIDEO) }
    }

    /** The picker's title: "Choose a photo", "Choose videos", "Choose photos and videos". */
    fun pickTitle(kinds: Set<FormatKind>, multiple: Boolean): String {
        val photo = FormatKind.IMAGE in kinds
        val video = FormatKind.VIDEO in kinds
        return when {
            photo && video -> if (multiple) "Choose photos and videos" else "Choose a photo or video"
            video -> if (multiple) "Choose videos" else "Choose a video"
            else -> if (multiple) "Choose photos" else "Choose a photo"
        }
    }

    /** True when an item of [mime] answers a picker asking for [type] / [extraMimes] (wildcards allowed). */
    fun accepts(mime: String, type: String?, extraMimes: List<String>): Boolean {
        val asked = extraMimes.ifEmpty { listOfNotNull(type) }.map { it.lowercase(Locale.ROOT) }
            .filter { it.contains('/') && !it.startsWith("vnd.android.cursor") }
        if (asked.isEmpty()) return true
        val m = mime.lowercase(Locale.ROOT)
        return asked.any { a -> a == "*/*" || a == m || (a.endsWith("/*") && m.startsWith(a.dropLast(1))) }
    }
}
