package com.markfoundry.gallery.data.drive

import android.database.Cursor
import java.io.FileNotFoundException
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The DocumentsContract children query, read from a fake cursor (Cursor is an interface, so no Robolectric). */
class DriveListingTest {
    private val dir = "vnd.android.document/directory"

    /** A cursor over [rows] (column name to value); a column no row has is not in the cursor. */
    private fun cursor(rows: List<Map<String, Any?>>): Cursor {
        val columns = rows.flatMap { it.keys }.distinct()
        var at = -1
        return Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, args ->
            fun value(): Any? = rows[at][columns[args!![0] as Int]]
            when (method.name) {
                "getColumnIndex" -> columns.indexOf(args!![0] as String)
                "moveToNext" -> (++at < rows.size)
                "isNull" -> value() == null
                "getString" -> value() as String?
                "getLong" -> (value() as Number?)?.toLong() ?: 0L
                "getInt" -> (value() as Number?)?.toInt() ?: 0
                "close" -> null
                else -> error("unexpected Cursor.${method.name}")
            }
        } as Cursor
    }

    private fun row(id: String, name: String?, mime: String?, size: Long? = 1_000, modified: Long? = 1_700_000_000_000L) = mapOf(
        "document_id" to id, "_display_name" to name, "mime_type" to mime, "_size" to size, "last_modified" to modified, "flags" to 0,
    )

    @Test
    fun everyColumnLandsInItsField() {
        val f = DocumentRows.read(cursor(listOf(row("1234-ABCD:DCIM/IMG_1.jpg", "IMG_1.jpg", "image/jpeg", 4_200_000, 1_700_000_123_000L))))
        val e = f.media.single()
        assertEquals("1234-ABCD:DCIM/IMG_1.jpg", e.docId)
        assertEquals("IMG_1.jpg", e.name)
        assertEquals("image/jpeg", e.mime)
        assertEquals(4_200_000L, e.sizeBytes)
        assertEquals(1_700_000_123_000L, e.modifiedMs)
        assertEquals(DriveKind.PHOTO, e.kind)
    }

    @Test
    fun aProviderThatMakesThumbnailsIsToldFromItsFlags() {
        val f = DocumentRows.read(
            cursor(
                listOf(
                    row("a", "IMG_1.jpg", "image/jpeg") + ("flags" to 1),
                    row("b", "IMG_2.jpg", "image/jpeg") + ("flags" to 0x21),
                    row("c", "IMG_3.jpg", "image/jpeg"),
                ),
            ),
        )
        assertEquals(listOf(true, true, false), f.media.sortedBy { it.name }.map { it.providesThumbnail })
    }

    @Test
    fun aListingWithNoFlagsColumnMakesNoClaimAboutThumbnails() {
        val f = DocumentRows.read(cursor(listOf(mapOf("document_id" to "a", "_display_name" to "IMG_1.jpg", "mime_type" to "image/jpeg"))))
        assertFalse(f.media.single().providesThumbnail)
    }

    @Test
    fun foldersComeFirstThenPhotosAndVideosInNaturalNameOrder() {
        val f = DocumentRows.read(
            cursor(
                listOf(
                    row("a", "IMG_10.jpg", "image/jpeg"),
                    row("b", "Zebra", dir, null),
                    row("c", "IMG_2.jpg", "image/jpeg"),
                    row("d", "apple", dir, null),
                    row("e", "clip.MP4", "video/mp4"),
                ),
            ),
        )
        assertEquals(listOf("apple", "Zebra"), f.folders.map { it.name })
        assertEquals(listOf("clip.MP4", "IMG_2.jpg", "IMG_10.jpg"), f.media.map { it.name })
        assertEquals(listOf(DriveKind.FOLDER, DriveKind.FOLDER, DriveKind.VIDEO, DriveKind.PHOTO, DriveKind.PHOTO), f.entries.map { it.kind })
    }

    @Test
    fun aGenericTypeIsToldByTheExtension() {
        val f = DocumentRows.read(cursor(listOf(row("a", "IMG_1.HEIC", "application/octet-stream"), row("b", "a.mp4", null))))
        assertEquals(listOf(DriveKind.VIDEO, DriveKind.PHOTO), f.media.map { it.kind })
    }

    @Test
    fun otherFilesAreCountedNotListed() {
        val f = DocumentRows.read(cursor(listOf(row("a", "notes.txt", "text/plain"), row("b", "song.mp3", "audio/mpeg"), row("c", "IMG.jpg", "image/jpeg"))))
        assertEquals(1, f.media.size)
        assertEquals(2, f.otherFiles)
    }

    @Test
    fun hiddenFilesAndFoldersAreLeftOut() {
        val f = DocumentRows.read(cursor(listOf(row("a", ".thumbnails", dir, null), row("b", ".trashed-1.jpg", "image/jpeg"), row("c", "IMG.jpg", "image/jpeg"))))
        assertEquals(listOf("IMG.jpg"), f.entries.map { it.name })
        assertEquals(0, f.otherFiles)
    }

    @Test
    fun rowsWithoutAnIdOrNameAreSkipped() {
        val f = DocumentRows.read(cursor(listOf(row("a", null, "image/jpeg"), row("", "x.jpg", "image/jpeg"), row("c", "ok.jpg", "image/jpeg"))))
        assertEquals(listOf("ok.jpg"), f.media.map { it.name })
    }

    @Test
    fun missingSizeAndTimeReadAsUnknown() {
        val f = DocumentRows.read(cursor(listOf(row("a", "x.jpg", "image/jpeg", size = null, modified = null))))
        assertEquals(-1L, f.media.single().sizeBytes)
        assertEquals(0L, f.media.single().modifiedMs)
    }

    @Test
    fun aCursorWithoutTheOptionalColumnsStillReads() {
        val f = DocumentRows.read(cursor(listOf(mapOf("document_id" to "a", "_display_name" to "x.jpg", "mime_type" to "image/jpeg"))))
        assertEquals("x.jpg", f.media.single().name)
        assertEquals(-1L, f.media.single().sizeBytes)
    }

    @Test
    fun anEmptyFolderIsEmpty() {
        val f = DocumentRows.read(cursor(emptyList()))
        assertTrue(f.entries.isEmpty())
        assertEquals(0, f.otherFiles)
        assertTrue(f.isEmpty)
    }

    @Test
    fun theNaturalOrderComparesNumbersAsNumbers() {
        assertTrue(DocumentRows.natural("IMG_2.jpg", "IMG_10.jpg") < 0)
        assertTrue(DocumentRows.natural("img_1.jpg", "IMG_1.jpg") == 0)
        assertTrue(DocumentRows.natural("a", "B") < 0)
        assertTrue(DocumentRows.natural("file9", "file10") < 0)
        assertFalse(DocumentRows.natural("b", "a") < 0)
    }

    // ---- what went wrong

    @Test
    fun aDriveThatIsGoneIsNotConnected() {
        assertEquals(DriveProblem.NOT_CONNECTED, DriveErrors.classify(null))
        assertEquals(DriveProblem.NOT_CONNECTED, DriveErrors.classify(FileNotFoundException("Missing root")))
        assertEquals(DriveProblem.NOT_CONNECTED, DriveErrors.classify(IllegalStateException("provider died")))
        assertEquals(DriveProblem.NOT_CONNECTED, DriveErrors.classify(IllegalArgumentException("Failed to find root")))
    }

    @Test
    fun aTakenBackGrantIsNoAccess() {
        assertEquals(DriveProblem.NO_ACCESS, DriveErrors.classify(SecurityException("Permission Denial")))
        assertEquals(DriveProblem.NO_ACCESS, DriveErrors.classify(java.io.IOException("wrapped", SecurityException("revoked"))))
    }
}
