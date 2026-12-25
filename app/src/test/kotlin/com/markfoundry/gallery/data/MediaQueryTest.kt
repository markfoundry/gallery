package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.FormatKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaQueryTest {
    @Test
    fun theSelectionKeepsTheTypedRowsAndAddsUntypedPhotosAndVideosOnly() {
        val s = MediaQuery.SELECTION
        assertTrue(s, s.startsWith("media_type IN (1, 3) OR (media_type = 0 AND "))
        assertTrue(s, "mime_type LIKE 'image/%'" in s && "mime_type LIKE 'video/%'" in s)
        // Audio (2), playlists (4), subtitles (5) and documents (6) are never asked for; neither is a bare mime test
        // (a type-2 row with a video MIME type would come back otherwise).
        assertFalse(s, "audio" in s)
        assertFalse(s, Regex("""^\s*mime_type""").containsMatchIn(s))
        // Hidden folders and files (a name starting with a dot) stay out, as MediaStore keeps them out of its typed rows.
        assertTrue(s, "relative_path NOT LIKE '.%'" in s && "relative_path NOT LIKE '%/.%'" in s && "_display_name NOT LIKE '.%'" in s)
    }

    @Test
    fun anExtraConditionIsAndedWithTheWholeSelection() {
        // Without the brackets, "a OR b AND c" would let every typed row through.
        assertEquals("(${MediaQuery.SELECTION}) AND _id IN (?)", MediaQuery.selection("_id IN (?)"))
        assertEquals(MediaQuery.SELECTION, MediaQuery.selection(null))
    }

    @Test
    fun typedRowsKeepTheirType() {
        assertEquals(FormatKind.IMAGE, MediaQuery.kind(1, "image/jpeg", "a.jpg"))
        assertEquals(FormatKind.VIDEO, MediaQuery.kind(3, "video/mp4", "a.mp4"))
        // MediaStore said video: an odd MIME type does not turn it into something else.
        assertEquals(FormatKind.VIDEO, MediaQuery.kind(3, "application/octet-stream", "a.bin"))
        assertEquals(FormatKind.IMAGE, MediaQuery.kind(1, null, null))
    }

    @Test
    fun untypedRowsAreClassifiedByMimeThenExtension() {
        assertEquals(FormatKind.IMAGE, MediaQuery.kind(0, "image/heic", "a.heic"))
        assertEquals(FormatKind.IMAGE, MediaQuery.kind(0, "image/jxl", "a.jxl"))
        assertEquals(FormatKind.VIDEO, MediaQuery.kind(0, "video/x-matroska", "a.mkv"))
        assertEquals(FormatKind.VIDEO, MediaQuery.kind(0, "video/webm", "a.webm"))
        assertEquals(FormatKind.IMAGE, MediaQuery.kind(0, "application/octet-stream", "RAW_1.ARW"))
        assertEquals(FormatKind.VIDEO, MediaQuery.kind(0, null, "clip.MOV"))
    }

    @Test
    fun nonMediaIsNeverAPhotoOrVideo() {
        assertNull(MediaQuery.kind(0, "audio/mpeg", "song.mp3"))
        assertNull(MediaQuery.kind(0, "application/pdf", "a.pdf"))
        assertNull(MediaQuery.kind(0, "application/vnd.android.package-archive", "a.apk"))
        assertNull(MediaQuery.kind(0, "application/octet-stream", "a.bin"))
        assertNull(MediaQuery.kind(0, null, null))
        // Other MediaStore types, whatever their MIME type says.
        assertNull(MediaQuery.kind(2, "video/mp4", "voice.mp4"))
        assertNull(MediaQuery.kind(4, "image/jpeg", "a.jpg"))
        assertNull(MediaQuery.kind(6, "image/png", "a.png"))
    }

    @Test
    fun vagueMimeTypesTakeTheExtensionsType() {
        assertEquals("image/heic", MediaQuery.mime("application/octet-stream", "a.HEIC"))
        assertEquals("image/jpeg", MediaQuery.mime("image/jpeg", "a.png"))
        assertEquals("video/x-matroska", MediaQuery.mime(null, "a.mkv"))
    }

    @Test
    fun aNomediaFileInTheFolderOrAnyParentHidesAnUntypedRow() {
        val nomedia = setOf("Pictures/Private/.nomedia", "Download/.nomedia")
        val asked = mutableListOf<String>()
        val hidden = HiddenFolders { path -> asked += path; path in nomedia }
        assertTrue(hidden.isHidden("Pictures/Private/", "a.heic"))
        assertTrue(hidden.isHidden("Pictures/Private/Deeper/", "b.heic"))
        assertTrue(hidden.isHidden("Download/x/", "c.mkv"))
        assertFalse(hidden.isHidden("Pictures/Public/", "d.heic"))
        assertFalse(hidden.isHidden("DCIM/Camera", "e.heic"))
        // Folder answers are kept for the read: Pictures/Private was asked once although two rows sit under it.
        assertEquals(1, asked.count { it == "Pictures/Private/.nomedia" })
        // The volume root is never asked: a stray .nomedia there would hide everything.
        assertFalse(asked.toString(), ".nomedia" in asked)
    }

    @Test
    fun dotFoldersAndDotFilesAreHiddenWithoutAsking() {
        val hidden = HiddenFolders { error("not asked") }
        assertTrue(hidden.isHidden("Pictures/.thumbnails/", "a.jpg"))
        assertTrue(hidden.isHidden(".hidden/", "a.jpg"))
        assertTrue(hidden.isHidden("Pictures/", ".secret.jpg"))
    }

    @Test
    fun aFolderThatCannotBeCheckedCountsAsHidden() {
        // Better a missing photo than one the user hid showing up.
        val hidden = HiddenFolders { throw SecurityException("no") }
        assertTrue(hidden.isHidden("Pictures/x/", "a.heic"))
    }

    @Test
    fun rootFilesAreCheckedOnlyForTheirOwnName() {
        val hidden = HiddenFolders { error("not asked") }
        assertFalse(hidden.isHidden("", "a.heic"))
        assertFalse(hidden.isHidden("/", "a.heic"))
    }
}
