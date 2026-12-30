package com.markfoundry.sealedbucket.domain

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupLayoutTest {
    private val utc = ZoneId.of("UTC")

    private fun source(path: String = "DCIM/Camera/", name: String = "IMG_1.jpg", dateMs: Long = 0) =
        BackupSource(key = path + name, name = name, relativePath = path, sizeBytes = 10, modifiedMs = 1_000, dateMs = dateMs, mediaId = 1, mime = "image/jpeg")

    @Test
    fun byDateMakesYearAndMonthFolders() {
        // 2026-12-24 10:00 UTC.
        val s = source(dateMs = 1_798_106_400_000L)
        assertEquals(listOf("2026", "12"), BackupLayout.folders(BackupArrangement.BY_DATE, s, utc))
    }

    @Test
    fun byDateUsesTheLocalMonthAtTheEdgeOfAMonth() {
        // 2026-12-31 23:30 UTC is already January in Kolkata.
        val s = source(dateMs = 1_798_759_800_000L)
        assertEquals(listOf("2026", "12"), BackupLayout.folders(BackupArrangement.BY_DATE, s, utc))
        assertEquals(listOf("2027", "01"), BackupLayout.folders(BackupArrangement.BY_DATE, s, ZoneId.of("Asia/Kolkata")))
    }

    @Test
    fun aFileWithNoDateGoesToUndated() {
        assertEquals(listOf("Undated"), BackupLayout.folders(BackupArrangement.BY_DATE, source(dateMs = 0), utc))
    }

    @Test
    fun mirrorKeepsTheFoldersAsOnThePhone() {
        assertEquals(listOf("DCIM", "Camera"), BackupLayout.folders(BackupArrangement.MIRROR, source("DCIM/Camera/"), utc))
        assertEquals(listOf("Pictures", "Trips", "Goa"), BackupLayout.folders(BackupArrangement.MIRROR, source("Pictures/Trips/Goa"), utc))
    }

    @Test
    fun mirrorWithNoPathUsesOther() {
        assertEquals(listOf("Other"), BackupLayout.folders(BackupArrangement.MIRROR, source(""), utc))
    }

    @Test
    fun aFolderNameCanNeverEscapeTheDestination() {
        assertEquals(listOf("_", "_", "x"), BackupLayout.folders(BackupArrangement.MIRROR, source("../../x/"), utc))
        assertEquals("_", BackupLayout.safeSegment(".."))
        assertEquals("_", BackupLayout.safeSegment("."))
        assertEquals("a_b", BackupLayout.safeSegment("a/b"))
        assertEquals("a_b", BackupLayout.safeSegment("a\\b"))
    }

    @Test
    fun characterTheDriveMayRefuseAreReplaced() {
        assertEquals("a_b_c_d_e_f_g_h", BackupLayout.safeSegment("a:b*c?d\"e<f>g|h"))
        assertEquals("trip", BackupLayout.safeSegment("trip. "))
        assertEquals("_", BackupLayout.safeSegment("   "))
        assertEquals("a_b", BackupLayout.safeSegment("a\u0000b"))
    }

    @Test
    fun aLongNameKeepsItsExtension() {
        val name = "x".repeat(400) + ".jpg"
        val safe = BackupLayout.fileName(name)
        assertTrue(safe.endsWith(".jpg"))
        assertTrue(safe.length <= BackupLayout.MAX_NAME)
    }

    @Test
    fun namesAreCutByUtf8BytesNotCharacters() {
        // 255 bytes is the limit of FAT, exFAT and ext4: 100 Hindi letters are 300 bytes, not 100.
        val name = "\u0915".repeat(100) + ".jpg"
        val safe = BackupLayout.fileName(name)
        assertTrue(safe.endsWith(".jpg"))
        assertTrue("${safe.toByteArray().size} bytes", safe.toByteArray().size <= BackupLayout.MAX_NAME)
        assertTrue(safe.length < 100)
        // An emoji is four bytes and two chars: never cut in the middle.
        val emoji = BackupLayout.fileName("\uD83D\uDE00".repeat(80) + ".png")
        assertTrue(emoji.toByteArray().size <= BackupLayout.MAX_NAME)
        assertEquals(emoji, String(emoji.toByteArray()))
        val folder = BackupLayout.safeSegment("\u0915".repeat(100))
        assertTrue(folder.toByteArray().size <= 120)
    }

    @Test
    fun theTempNameStillFitsAfterTheLongestName() {
        val name = BackupLayout.fileName("\u0915".repeat(200) + ".jpeg")
        val numbered = BackupLayout.freeName(name) { it == name || it.endsWith(" (1).jpeg") }
        assertTrue(numbered.endsWith(" (2).jpeg"))
        assertTrue(BackupLayout.tempName(numbered).toByteArray().size <= 255)
    }

    @Test
    fun theDeleteCharacterIsReplacedToo() {
        assertEquals("a_b", BackupLayout.safeSegment("a\u007fb"))
        assertEquals("a_b.jpg", BackupLayout.fileName("a\u007fb.jpg"))
    }

    @Test
    fun anEmptyNameBecomesFile() {
        assertEquals("file", BackupLayout.fileName(""))
        assertEquals("file", BackupLayout.fileName("..."))
    }

    @Test
    fun aFreeNameIsKept() {
        assertEquals("IMG_1.jpg", BackupLayout.freeName("IMG_1.jpg") { false })
    }

    @Test
    fun aTakenNameGetsASuffixBeforeTheExtension() {
        val taken = setOf("IMG_1.jpg")
        assertEquals("IMG_1 (1).jpg", BackupLayout.freeName("IMG_1.jpg") { it in taken })
        val more = setOf("IMG_1.jpg", "IMG_1 (1).jpg", "IMG_1 (2).jpg")
        assertEquals("IMG_1 (3).jpg", BackupLayout.freeName("IMG_1.jpg") { it in more })
    }

    @Test
    fun suffixesWorkWithoutAnExtensionAndWithManyDots() {
        assertEquals("README (1)", BackupLayout.freeName("README") { it == "README" })
        assertEquals("a.b (1).jpg", BackupLayout.freeName("a.b.jpg") { it == "a.b.jpg" })
        assertEquals(".hidden (1)", BackupLayout.freeName(".hidden") { it == ".hidden" })
    }

    @Test
    fun theTempNameIsOursAndIsRecognised() {
        val temp = BackupLayout.tempName("IMG_1.jpg")
        assertTrue(BackupLayout.isTemp(temp))
        assertFalse(BackupLayout.isTemp("IMG_1.jpg"))
        assertFalse(BackupLayout.isTemp("notes.part"))
    }

    @Test
    fun theDestinationPathJoinsFoldersAndName() {
        assertEquals("2026/12/IMG_1.jpg", BackupLayout.path(listOf("2026", "12"), "IMG_1.jpg"))
    }
}
