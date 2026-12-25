package com.markfoundry.gallery.data

import android.database.Cursor
import com.markfoundry.gallery.domain.FormatKind
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MediaQueryTest {
    @Test
    fun theLibraryIsTheTypedQueryAsBeforePlusAnUntypedOne() {
        // The typed half is main's query, word for word: one query with both halves (an OR, or IN (0, 1, 3)) made
        // MediaStore's answer several times slower on the emulator (docs/PERFORMANCE.md).
        assertEquals("media_type IN (1, 3)", MediaQuery.TYPED)
        val s = MediaQuery.UNTYPED
        assertTrue(s, s.startsWith("media_type = 0 AND "))
        assertTrue(s, "mime_type LIKE 'image/%'" in s && "mime_type LIKE 'video/%'" in s)
        // Audio (2), playlists (4), subtitles (5) and documents (6) are never asked for.
        assertFalse(s, "audio" in s)
        // Hidden folders and files (a name starting with a dot) stay out, as MediaStore keeps them out of its typed rows.
        assertTrue(s, "relative_path NOT LIKE '.%'" in s && "relative_path NOT LIKE '%/.%'" in s && "_display_name NOT LIKE '.%'" in s)
    }

    @Test
    fun anExtraConditionIsAndedWithEachHalf() {
        assertEquals(listOf("(${MediaQuery.TYPED}) AND _id IN (?)", "(${MediaQuery.UNTYPED}) AND _id IN (?)"), MediaQuery.selections("_id IN (?)"))
        assertEquals(listOf(MediaQuery.TYPED, MediaQuery.UNTYPED), MediaQuery.selections(null))
    }

    @Test
    fun bothHalvesAreReadOrTheReadFails() {
        val typed = FakeCursor()
        val untyped = FakeCursor()
        val asked = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        assertNotNull(MediaQuery.both(null) { sel -> asked += sel; if (sel == MediaQuery.TYPED) typed.cursor else untyped.cursor })
        assertEquals(setOf(MediaQuery.TYPED, MediaQuery.UNTYPED), asked)
        assertFalse(typed.closed || untyped.closed)

        // Either half missing: no library (a half-read library would look like deletions), and nothing left open.
        val a = FakeCursor()
        assertNull(MediaQuery.both(null) { sel -> if (sel == MediaQuery.TYPED) a.cursor else null })
        assertTrue(a.closed)
        val b = FakeCursor()
        assertNull(MediaQuery.both(null) { sel -> if (sel == MediaQuery.TYPED) null else b.cursor })
        assertTrue(b.closed)
    }

    @Test
    fun aFailingHalfClosesTheOtherAndIsNotSwallowed() {
        for (failing in listOf(MediaQuery.TYPED, MediaQuery.UNTYPED)) {
            val other = FakeCursor()
            try {
                MediaQuery.both(null) { sel -> if (sel == failing) error("provider died") else other.cursor }
                fail("the exception is not swallowed")
            } catch (e: IllegalStateException) {
                assertEquals("provider died", e.message)
                assertTrue(failing, other.closed)
            }
        }
    }

    @Test
    fun theUntypedHalfIsAskedAgainOnlyAMinuteAfterAReadFoundNone() {
        var now = 1_000L
        val gate = UntypedGate(MediaQuery.UNTYPED_RECHECK_MS) { now }
        assertTrue("a new process always asks", gate.ask())
        gate.saw(0)
        assertFalse(gate.ask())
        now += MediaQuery.UNTYPED_RECHECK_MS - 1
        assertFalse(gate.ask())
        now += 1
        assertTrue(gate.ask())
        gate.saw(2)
        now += 10 * MediaQuery.UNTYPED_RECHECK_MS
        assertTrue("while untyped rows exist every read asks", gate.ask())
        gate.saw(2)
        assertTrue(gate.ask())
    }

    @Test
    fun aClosedGateRunsOnlyTheTypedQueryAndAWholeReadSetsIt() {
        var now = 0L
        val gate = UntypedGate(MediaQuery.UNTYPED_RECHECK_MS) { now }
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        val none = FakeCursor(count = 0)
        assertNotNull(MediaQuery.both(null, gate) { sel -> asked += sel; if (sel == MediaQuery.TYPED) FakeCursor().cursor else none.cursor })
        assertEquals(2, asked.size)
        assertFalse("no untyped row: the gate closes", gate.ask())

        asked.clear()
        val typed = FakeCursor()
        assertTrue(MediaQuery.both(null, gate) { sel -> asked += sel; typed.cursor } === typed.cursor)
        assertEquals(listOf(MediaQuery.TYPED), asked)

        // A fetch by id (an extra condition) says nothing about the whole library.
        now += MediaQuery.UNTYPED_RECHECK_MS
        MediaQuery.both("_id IN (?)", gate) { FakeCursor(count = 0).cursor }
        assertTrue(gate.ask())
        MediaQuery.both(null, gate) { sel -> if (sel == MediaQuery.TYPED) FakeCursor().cursor else FakeCursor(count = 1).cursor }
        now += 10 * MediaQuery.UNTYPED_RECHECK_MS
        assertTrue(gate.ask())
    }

    private class FakeCursor(private val count: Int = 0) {
        @Volatile var closed = false
        val cursor: Cursor = Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, m, _ ->
            when (m.name) {
                "close" -> { closed = true; null }
                "isClosed" -> closed
                "getCount" -> count
                else -> null
            }
        } as Cursor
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
