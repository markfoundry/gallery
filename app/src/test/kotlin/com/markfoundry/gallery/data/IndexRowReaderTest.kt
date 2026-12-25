package com.markfoundry.gallery.data

import android.database.Cursor
import java.lang.reflect.Proxy
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The index reads MediaStore rows into the very items [MediaSource] makes of them (the verifier relies on it). */
class IndexRowReaderTest {
    private fun cursor(rows: List<Map<String, Any?>>): Cursor {
        val columns = (rows.firstOrNull() ?: row(0)).keys.toList()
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

    private fun row(id: Long, type: Int = 1, name: String? = "IMG_$id.jpg", taken: Long? = 1_700_000_000_000L - id, extra: Map<String, Any?> = emptyMap()) = mapOf(
        "_id" to id, "media_type" to type, "mime_type" to if (type == 3) "video/mp4" else "image/jpeg", "_display_name" to name,
        "datetaken" to taken, "date_added" to 1_700_000_200L, "date_modified" to 1_700_000_100L + id, "_size" to id * 1000, "width" to 4000,
        "height" to 3000, "duration" to if (type == 3) 12_000 else null, "bucket_display_name" to "Camera", "relative_path" to "DCIM/Camera/",
        "is_favorite" to (id % 2).toInt(), "date_expires" to null, "generation_modified" to 500 + id,
    ) + extra

    @Test
    fun rowsBecomeTheSameItemsAsMediaSourceMakes() {
        val rows = listOf(
            row(1), row(2, type = 3), row(3, name = "IMG_20231224_101500.jpg", taken = 0), row(4, name = null, taken = null),
            row(5, name = "1705312345678.jpg", taken = 0), row(6, extra = mapOf("bucket_display_name" to null, "relative_path" to null)),
            row(7, name = "DSC0007.JPG", taken = 0),
        )
        val expected = MediaSource.read(cursor(rows))
        val c = cursor(rows)
        val reader = IndexRowReader(c)
        val read = buildList { while (c.moveToNext()) add(reader.read()) }
        val now = System.currentTimeMillis()
        assertEquals(expected, read.map { it.item(now, ZoneId.systemDefault()) }.sortedWith(LibraryIndex.NEWEST_FIRST))
        assertEquals(505L, read.first { it.id == 5L }.generation)
    }

    @Test
    fun datesSetInPhotosApplyTheSameWayInBothReaders() {
        val rows = listOf(row(1), row(2, type = 3), row(3, name = "IMG_20231224_101500.jpg", taken = 0), row(4, taken = 0))
        val dates = DateOverrides.EMPTY.set(
            listOf(
                DateKey(2, "DCIM/Camera/", "IMG_2.jpg", 2000) to 1_500_000_000_000L,
                // Found by folder, name and size under a new id.
                DateKey(99, "DCIM/Camera/", "IMG_20231224_101500.jpg", 3000) to 1_400_000_000_000L,
            ),
        ).first
        val expected = MediaSource.read(cursor(rows), dates)
        assertEquals(listOf(DateSource.SET, DateSource.SET), expected.filter { it.id == 2L || it.id == 3L }.map { it.dateSource })
        val c = cursor(rows)
        val reader = IndexRowReader(c)
        val read = buildList { while (c.moveToNext()) add(reader.read()) }
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val viaIndex = read.map { it.item(now, zone, dates.millisFor(it.id, it.relativePath, it.name, it.sizeBytes)) }
        assertEquals(expected, viaIndex.sortedWith(LibraryIndex.NEWEST_FIRST))
    }

    @Test
    fun untypedAndHiddenRowsAreKeptForTheSyncAndShownLikeMediaSourceShowsThem() {
        val rows = listOf(
            row(1, type = 0, name = "a.heic", extra = mapOf("mime_type" to "image/heic")),
            row(2, type = 0, name = "b.webm", extra = mapOf("mime_type" to "video/webm")),
            row(3, type = 0, name = "c.heic", extra = mapOf("mime_type" to "image/heic", "relative_path" to "Pictures/Private/")),
            row(4, type = 0, name = "d.mp3", extra = mapOf("mime_type" to "audio/mpeg")),
            row(5),
        )
        val hidden = HiddenFolders { it == "Pictures/Private/.nomedia" }
        val c = cursor(rows)
        val reader = IndexRowReader(c, hidden)
        val read = buildList { while (c.moveToNext()) add(reader.read()) }.associateBy { it.id }
        // Every row stays in the index (the id pass lists them all), but hidden ones are never shown.
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), read.keys)
        assertEquals(listOf(3L, 4L), read.values.filter { it.hidden }.map { it.id }.sorted())
        assertEquals(listOf(1L, 2L, 3L, 4L), read.values.filter { it.untyped }.map { it.id }.sorted())
        assertEquals(true, read.getValue(2).isVideo)
        val now = System.currentTimeMillis()
        val shown = read.values.filter { !it.hidden }.map { it.item(now, ZoneId.systemDefault()) }.sortedWith(LibraryIndex.NEWEST_FIRST)
        assertEquals(MediaSource.read(cursor(rows), hidden = HiddenFolders { it == "Pictures/Private/.nomedia" }), shown)
        assertEquals(true, shown.first { it.id == 1L }.untyped)
    }

    @Test
    fun repeatedFolderNamesAreOneString() {
        // Two equal strings that are different objects, as a real cursor returns them.
        fun fresh(s: String) = String(s.toCharArray())
        val c = cursor(List(2) { row(it + 1L, extra = mapOf("bucket_display_name" to fresh("Camera"), "mime_type" to fresh("image/jpeg"))) })
        val reader = IndexRowReader(c)
        val read = buildList { while (c.moveToNext()) add(reader.read()) }
        assertSame(read[0].bucket, read[1].bucket)
        assertSame(read[0].mime, read[1].mime)
    }
}
