package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem

/** A device folder. [items] is newest first, like the library. */
data class Album(
    val key: String,
    val name: String,
    val path: String,
    val items: List<MediaItem>,
) {
    val count: Int get() = items.size
    val cover: MediaItem get() = items.first()
}

enum class CollectionKind(val title: String) {
    FAVORITES("Favorites"),
    VIDEOS("Videos"),
    SCREENSHOTS("Screenshots"),
    RECENT("Recently added"),
    TRASH("Trash"),
}

object Albums {
    /** Folders (by relative path), the one with the newest photo first. Empty folders do not exist here. */
    fun from(items: List<MediaItem>): List<Album> =
        items.groupBy { it.relativePath.ifEmpty { it.bucket } }
            .map { (path, list) ->
                Album(
                    key = path,
                    name = list.first().bucket.ifEmpty { path.trimEnd('/').substringAfterLast('/') }.ifEmpty { "Other" },
                    path = path,
                    items = list,
                )
            }
            .sortedByDescending { it.items.first().takenMs }

    fun isScreenshot(item: MediaItem): Boolean =
        item.relativePath.contains("screenshot", ignoreCase = true) || item.bucket.contains("screenshot", ignoreCase = true)

    /** Items of a smart collection. TRASH is not here: the trash is loaded separately. */
    fun collection(kind: CollectionKind, items: List<MediaItem>, nowMs: Long = System.currentTimeMillis()): List<MediaItem> =
        when (kind) {
            CollectionKind.FAVORITES -> items.filter { it.favorite }
            CollectionKind.VIDEOS -> items.filter { it.isVideo }
            CollectionKind.SCREENSHOTS -> items.filter(::isScreenshot)
            CollectionKind.RECENT -> items.filter { it.takenMs > nowMs - 30L * 86_400_000L }
            CollectionKind.TRASH -> emptyList()
        }
}
