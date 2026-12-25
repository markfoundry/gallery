package com.markfoundry.gallery.data

import android.database.Cursor
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P1 #14: the MediaStore row mapping, read from a fake cursor (Cursor is an interface, so no Robolectric). */
class MediaSourceRowsTest {
    /** A cursor over [rows] (column name to value) answering only what MediaSource asks. */
    private fun cursor(rows: List<Map<String, Any?>>): Cursor {
        val columns = row(0).keys.toList()
        var at = -1
        return Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, args ->
            fun value(): Any? = rows[at][columns[args!![0] as Int]]
            when (method.name) {
                "getColumnIndexOrThrow" -> columns.indexOf(args!![0] as String).also { require(it >= 0) { "no column ${args[0]}" } }
                "moveToNext" -> (++at < rows.size)
                "getString" -> value() as String?
                "getLong" -> (value() as Number?)?.toLong() ?: 0L
                "getInt" -> (value() as Number?)?.toInt() ?: 0
                "close" -> null
                else -> error("unexpected Cursor.${method.name}")
            }
        } as Cursor
    }

    private fun row(id: Long, type: Int = 1, name: String = "IMG_$id.jpg", taken: Long = 1_700_000_000_000L, modified: Long = 1_700_000_100L, extra: Map<String, Any?> = emptyMap()) = mapOf(
        "_id" to id, "media_type" to type, "mime_type" to if (type == 3) "video/mp4" else "image/jpeg", "_display_name" to name,
        "datetaken" to taken, "date_added" to 1_700_000_200L, "date_modified" to modified, "_size" to id * 1000, "width" to 4000,
        "height" to 3000, "duration" to if (type == 3) 12_000 else null, "bucket_display_name" to "Camera", "relative_path" to "DCIM/Camera/",
        "is_favorite" to 0, "date_expires" to null,
    ) + extra

    @Test
    fun everyColumnLandsInItsFieldAndVideosAreKnownByMediaType() {
        val items = MediaSource.read(cursor(listOf(row(7, type = 3, extra = mapOf("is_favorite" to 1, "date_expires" to 1_800_000_000L)))))
        val v = items.single()
        assertEquals(7L, v.id)
        assertTrue(v.isVideo)
        assertEquals("video/mp4", v.mime)
        assertEquals(7000L, v.sizeBytes)
        assertEquals(12_000L, v.durationMs)
        assertEquals("DCIM/Camera/", v.relativePath)
        assertTrue(v.favorite)
        assertEquals(1_800_000_000L, v.expiresSec)
        assertEquals(1_700_000_100L, v.modifiedSec)
        assertEquals(DateSource.TAKEN, v.dateSource)
    }

    @Test
    fun newestFirstWithIdBreakingTiesAndNullsReadAsEmpty() {
        val items = MediaSource.read(
            cursor(
                listOf(
                    row(1, taken = 1_000_000_000_000L),
                    row(3, taken = 1_600_000_000_000L),
                    row(2, taken = 1_600_000_000_000L, extra = mapOf("_display_name" to null, "bucket_display_name" to null, "relative_path" to null)),
                ),
            ),
        )
        assertEquals(listOf(3L, 2L, 1L), items.map { it.id })
        val blank = items.first { it.id == 2L }
        assertEquals("", blank.name)
        assertEquals("", blank.bucket)
        assertFalse(blank.isVideo)
    }

    @Test
    fun aMissingDateTakenFallsBackThroughTheResolver() {
        val item = MediaSource.read(cursor(listOf(row(5, name = "IMG_20231224_101500.jpg", taken = 0)))).single()
        assertEquals(DateSource.FILENAME, item.dateSource)
        assertTrue(item.takenMs > 0)
    }

    @Test
    fun untypedPhotosAndVideosAreKnownByTheirMimeTypeAndReachedThroughTheFilesTable() {
        // Some phones leave HEIC, JPEG XL, MKV... as MEDIA_TYPE_NONE with a good MIME type (docs/FORMATS.md).
        val items = MediaSource.read(
            cursor(
                listOf(
                    row(1, type = 0, name = "a.heic", extra = mapOf("mime_type" to "image/heic")),
                    row(2, type = 0, name = "b.mkv", extra = mapOf("mime_type" to "video/x-matroska", "duration" to 3000)),
                    row(3, type = 0, name = "c.jxl", extra = mapOf("mime_type" to "application/octet-stream")),
                    row(4, type = 1),
                ),
            ),
        ).associateBy { it.id }
        assertFalse(items.getValue(1).isVideo)
        assertTrue(items.getValue(1).untyped)
        assertTrue(items.getValue(2).isVideo)
        assertEquals("video/x-matroska", items.getValue(2).mime)
        // A vague MIME type takes the extension's.
        assertEquals("image/jxl", items.getValue(3).mime)
        assertFalse(items.getValue(4).untyped)
    }

    @Test
    fun audioDocumentsAndHiddenFilesNeverReachPhotos() {
        val items = MediaSource.read(
            cursor(
                listOf(
                    row(1, type = 0, name = "song.mp3", extra = mapOf("mime_type" to "audio/mpeg")),
                    row(2, type = 0, name = "a.pdf", extra = mapOf("mime_type" to "application/pdf")),
                    row(3, type = 2, name = "voice.m4a", extra = mapOf("mime_type" to "video/mp4")),
                    row(4, type = 0, name = "secret.heic", extra = mapOf("mime_type" to "image/heic", "relative_path" to "Pictures/Private/")),
                    row(5, type = 0, name = "ok.heic", extra = mapOf("mime_type" to "image/heic", "relative_path" to "Pictures/Public/")),
                    // A typed row is MediaStore's own decision: no folder check.
                    row(6, type = 1, extra = mapOf("relative_path" to "Pictures/Private/")),
                ),
            ),
            hidden = HiddenFolders { it == "Pictures/Private/.nomedia" },
        )
        assertEquals(listOf(5L, 6L), items.map { it.id }.sorted())
    }

    @Test
    fun anEmptyCursorIsAnEmptyLibrary() {
        assertTrue(MediaSource.read(cursor(emptyList())).isEmpty())
    }
}
