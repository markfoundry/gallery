package com.markfoundry.gallery.ui.audio

import android.database.Cursor
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioLogicTest {
    private fun cursor(rows: List<Map<String, Any?>>): Cursor {
        val columns = AudioSource.PROJECTION.toList()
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

    private fun row(id: Long, name: String, title: String?, added: Long, mime: String = "audio/mpeg", extra: Map<String, Any?> = emptyMap()) = mapOf(
        "_id" to id, "title" to title, "_display_name" to name, "duration" to 222_000L, "_size" to 4_100_000L, "mime_type" to mime,
        "date_added" to added, "artist" to "<unknown>", "album" to "Music", "relative_path" to "Music/", "bitrate" to 128_000,
    ) + extra

    @Test
    fun audioRowsAreNewestFirstWithTheirDetails() {
        val tracks = AudioSource.rows(cursor(listOf(row(1, "a.mp3", "A", 100), row(2, "b.flac", "B", 300, "audio/flac"), row(3, "c.ogg", null, 200, "application/ogg"))))
        assertEquals(listOf(2L, 3L, 1L), tracks.map { it.id })
        val a = tracks.last()
        assertEquals("A", a.title)
        assertEquals(222_000L, a.durationMs)
        assertEquals(128_000, a.bitrate)
        // MediaStore's "<unknown>" artist is no artist.
        assertNull(a.artist)
        // No title: the file name without its extension.
        assertEquals("c", tracks[1].title)
    }

    @Test
    fun theRowLineSaysLengthSizeAndFormat() {
        val t = AudioTrack(1, "Song", "song.mp3", 222_000, 4_100_000, "audio/mpeg", 0)
        assertEquals("3:42 · 4.1 MB · MP3", AudioText.row(t))
        assertEquals("4.1 MB · FLAC", AudioText.row(t.copy(durationMs = 0, mime = "audio/flac", name = "a.flac")))
        assertEquals("MP3 3:42", AudioText.formatLine(t))
        assertEquals("128 kbps", AudioText.bitrate(128_000))
        assertEquals("1.4 Mbps", AudioText.bitrate(1_411_200))
        assertNull(AudioText.bitrate(0))
    }

    @Test
    fun theInfoSheetListsWhatIsKnown() {
        val t = AudioTrack(1, "Song", "song.mp3", 222_000, 4_100_000, "audio/mpeg", 0, artist = "Band", album = "LP", relativePath = "Music/", bitrate = 320_000)
        val rows = AudioText.info(t)
        assertEquals(listOf("Format", "Length", "Bit rate", "Size", "Artist", "Album", "File", "Folder"), rows.map { it.first })
        assertEquals("MP3", rows.first().second)
        assertEquals("320 kbps", rows[2].second)
        // Unknown parts are left out, never shown as "0".
        val bare = AudioText.info(AudioTrack(2, "x", "x.wav", 0, 0, "audio/wav", 0))
        assertEquals(listOf("Format", "File"), bare.map { it.first })
    }

    @Test
    fun audioAccessIsAskedOnlyWhenTheListOpensAndSaysWhenItWasRefused() {
        // Android 12 and earlier: the storage permission the photos already use covers audio.
        assertEquals(AudioAccess.State.GRANTED, AudioAccess.state(sdk = 32, granted = false, storageGranted = true, asked = false, rationale = false))
        assertEquals(AudioAccess.State.ASK, AudioAccess.state(sdk = 33, granted = false, storageGranted = true, asked = false, rationale = false))
        assertEquals(AudioAccess.State.GRANTED, AudioAccess.state(sdk = 34, granted = true, storageGranted = false, asked = true, rationale = false))
        // Refused once: ask again from the button.
        assertEquals(AudioAccess.State.DENIED, AudioAccess.state(sdk = 34, granted = false, storageGranted = false, asked = true, rationale = true))
        // Refused for good: only system settings can change it.
        assertEquals(AudioAccess.State.DENIED_FOREVER, AudioAccess.state(sdk = 34, granted = false, storageGranted = false, asked = true, rationale = false))
        assertEquals("android.permission.READ_MEDIA_AUDIO", AudioAccess.permission(33))
        assertEquals("android.permission.READ_EXTERNAL_STORAGE", AudioAccess.permission(30))
    }

    @Test
    fun theLibraryRowShowsOnlyWhenThereIsAudioOrItCannotBeKnownYet() {
        assertTrue(AudioAccess.showRow(granted = false, count = null))
        assertTrue(AudioAccess.showRow(granted = true, count = 3))
        assertTrue(!AudioAccess.showRow(granted = true, count = 0))
        // Granted but not counted yet: wait instead of flashing the row.
        assertTrue(!AudioAccess.showRow(granted = true, count = null))
    }
}
