package com.markfoundry.gallery.data

import android.database.Cursor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as C
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cursor side of [MediaSource]: a provider that gives no cursor, or fails while answering, is a failed read and
 * never looks like an empty library. The ContentResolver call itself is Android-only and not covered here.
 */
class MediaSourceTest {
    /** A read-only cursor over [rows], enough of the interface for [MediaSource]. */
    private class FakeCursor(private val rows: List<Map<String, Any?>>, private val failAt: Int = -1) {
        private val columns = listOf(
            C._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, C.MIME_TYPE, C.DISPLAY_NAME, C.DATE_TAKEN, C.DATE_ADDED,
            C.DATE_MODIFIED, C.SIZE, C.WIDTH, C.HEIGHT, C.DURATION, C.BUCKET_DISPLAY_NAME, C.RELATIVE_PATH, C.IS_FAVORITE,
            C.DATE_EXPIRES,
        )
        private var pos = -1
        var closed = false

        val cursor: Cursor = Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, m, args ->
            fun value() = rows[pos][columns[args!![0] as Int]]
            when (m.name) {
                "getColumnIndexOrThrow" -> columns.indexOf(args!![0] as String).also { require(it >= 0) }
                "moveToNext" -> {
                    pos++
                    if (pos == failAt) throw IllegalStateException("provider died")
                    pos < rows.size
                }
                "getLong" -> (value() as Number?)?.toLong() ?: 0L
                "getInt" -> (value() as Number?)?.toInt() ?: 0
                "getString" -> value() as String?
                "close" -> {
                    closed = true
                    null
                }
                else -> throw UnsupportedOperationException(m.name)
            }
        } as Cursor
    }

    private fun row(id: Long, taken: Long, video: Boolean = false) = mapOf(
        C._ID to id,
        MediaStore.Files.FileColumns.MEDIA_TYPE to if (video) MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO else MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE,
        C.MIME_TYPE to if (video) "video/mp4" else "image/jpeg",
        C.DISPLAY_NAME to "IMG_$id.jpg",
        C.DATE_TAKEN to taken,
        C.DATE_ADDED to 1L,
        C.DATE_MODIFIED to 2L,
        C.SIZE to 100L,
        C.WIDTH to 4,
        C.HEIGHT to 3,
        C.RELATIVE_PATH to "DCIM/Camera/",
        C.BUCKET_DISPLAY_NAME to "Camera",
    )

    @Test
    fun aNullCursorIsAFailedReadNotAnEmptyLibrary() {
        val r = MediaSource.readCursor { null }
        assertTrue(r is MediaRead.Failed)
        assertNull((r as MediaRead.Failed).cause)
    }

    @Test
    fun aQueryThatThrowsIsAFailedReadWithItsCause() {
        val boom = SecurityException("no access")
        val r = MediaSource.readCursor { throw boom }
        assertSame(boom, (r as MediaRead.Failed).cause)
    }

    @Test
    fun aCursorThatDiesHalfWayIsAFailedReadAndIsClosed() {
        val fake = FakeCursor(listOf(row(1, 10), row(2, 20), row(3, 30)), failAt = 1)
        assertTrue(MediaSource.readCursor { fake.cursor } is MediaRead.Failed)
        assertTrue(fake.closed)
    }

    @Test
    fun aCursorWhoseCountThrowsIsClosedAndAFailedRead() {
        // The fake has no getCount: it throws, as a provider dying while it fills the first window would.
        val fake = FakeCursor(listOf(row(1, 10)))
        assertTrue(MediaSource.readCursor { fake.cursor.filled() } is MediaRead.Failed)
        assertTrue(fake.closed)
    }

    @Test
    fun anEmptyCursorIsAnEmptyLibrary() {
        val fake = FakeCursor(emptyList())
        assertEquals(MediaRead.Items(emptyList()), MediaSource.readCursor { fake.cursor })
        assertTrue(fake.closed)
    }

    @Test
    fun rowsAreReadNewestFirstWithStableTies() {
        val day = 1_700_000_000_000L
        val fake = FakeCursor(listOf(row(1, day), row(2, day + 30_000), row(3, day, video = true)))
        val items = (MediaSource.readCursor { fake.cursor } as MediaRead.Items).items
        assertEquals(listOf(2L, 3L, 1L), items.map { it.id })
        assertTrue(items[1].isVideo)
        assertFalse(items[0].isVideo)
        assertEquals("Camera", items[0].bucket)
    }
}
