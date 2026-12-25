package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import com.markfoundry.gallery.domain.LibraryStats
import com.markfoundry.gallery.domain.StatsCompute
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsIndexTest {
    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 12, 24, 12, 0).atZone(ist).toInstant().toEpochMilli()

    private fun item(id: Long, takenMs: Long = now - id * 3_600_000L, size: Long = 1_000, bucket: String = "Camera", path: String = "DCIM/Camera/", source: DateSource = DateSource.TAKEN, mime: String = "image/jpeg") = MediaItem(
        id = id, isVideo = mime.startsWith("video"), mime = mime, name = "IMG_$id.jpg", takenMs = takenMs, dateSource = source, sizeBytes = size,
        width = 1, height = 1, durationMs = 0, bucket = bucket, relativePath = path, favorite = false, modifiedSec = takenMs / 1000,
    )

    private val library = (1L..20L).map { item(it) }

    private val today = StatsCompute.epochDayOf(now, ist)

    private fun key(items: List<MediaItem> = library, zone: ZoneId = ist, details: Long = 0, day: Long = today) = StatsKey.of(items, zone, details, day)

    @Test
    fun theSameLibraryInAnyOrderHasTheSameKey() {
        assertEquals(key(), key(library.shuffled(java.util.Random(7))))
        assertEquals(key(), key(library.reversed()))
    }

    @Test
    fun anythingTheNumbersDependOnChangesTheKey() {
        val base = key()
        assertNotEquals("an added photo", base, key(library + item(99)))
        assertNotEquals("a removed photo", base, key(library.drop(1)))
        assertNotEquals("a resized file", base, key(library.map { if (it.id == 5L) it.copy(sizeBytes = 2_000) else it }))
        assertNotEquals("a new date", base, key(library.map { if (it.id == 5L) it.copy(takenMs = it.takenMs + 86_400_000L) else it }))
        assertNotEquals("a date that became an estimate", base, key(library.map { if (it.id == 5L) it.copy(dateSource = DateSource.MODIFIED) else it }))
        assertNotEquals("a moved folder", base, key(library.map { if (it.id == 5L) it.copy(relativePath = "Pictures/", bucket = "Pictures") else it }))
        assertNotEquals("a video made of a photo", base, key(library.map { if (it.id == 5L) it.copy(isVideo = true, mime = "video/mp4") else it }))
        assertNotEquals("another time zone", base, key(zone = ZoneId.of("America/Los_Angeles")))
        assertNotEquals("camera details read since", base, key(details = 25L))
        assertNotEquals("the next day: what lies after today moved", base, key(day = today + 1))
    }

    @Test
    fun whatTheNumbersDoNotShowDoesNotChangeTheKey() {
        val base = key()
        assertEquals("favourites", base, key(library.map { it.copy(favorite = !it.favorite) }))
        assertEquals("a rename", base, key(library.map { it.copy(name = "x_${it.id}.jpg") }))
    }

    @Test
    fun theKeyOfAnEmptyLibraryIsStillAKey() {
        assertEquals(key(emptyList()), key(emptyList()))
        assertNotEquals(key(emptyList()), key())
    }

    @Test
    fun aSavedResultComesBackExactly() {
        val dir = Files.createTempDirectory("stats-cache").toFile()
        try {
            val file = File(dir, StatsCacheFile.FILE_NAME)
            val items = library + item(30, source = DateSource.MODIFIED) + item(31, mime = "video/mp4", size = 50_000)
            val details = mapOf(1L to CameraDetail("Google", "Pixel 8", "Pixel 8 back camera", items[0].modifiedSec, items[0].sizeBytes))
            val stats = StatsCompute.of(items, ist, now, details)
            val k = StatsKey.of(items, ist, 1, today)
            StatsCacheFile(file).save(k, stats)
            val back = StatsCacheFile(file).load()
            assertNotNull(back)
            assertEquals(k, back!!.key)
            assertEquals(stats, back.stats)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aMissingBrokenOrOtherVersionFileIsNoCacheAndNeverACrash() {
        val dir = Files.createTempDirectory("stats-cache").toFile()
        try {
            val file = File(dir, StatsCacheFile.FILE_NAME)
            assertNull(StatsCacheFile(file).load())
            file.writeText("{oops")
            assertNull(StatsCacheFile(file).load())
            file.writeText("[]")
            assertNull(StatsCacheFile(file).load())
            file.writeText("""{"version":${StatsCompute.VERSION + 1},"key":{}}""")
            assertNull(StatsCacheFile(file).load())
            file.writeText("""{"version":${StatsCompute.VERSION}}""")
            assertNull(StatsCacheFile(file).load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aCachedResultIsUsedOnlyForTheKeyItWasMadeFor() {
        val dir = Files.createTempDirectory("stats-cache").toFile()
        try {
            val file = File(dir, StatsCacheFile.FILE_NAME)
            val cache = StatsCacheFile(file)
            val k = key()
            cache.save(k, StatsCompute.of(library, ist, now))
            val loaded = cache.load()!!
            assertTrue(loaded.matches(k))
            assertTrue("a newer library is stale but still shown while the new one is made", !loaded.matches(key(library + item(99))))
            assertNotNull(loaded.stats)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theStatsOf50kPhotosAreMadeFastAndTheirKeyFaster() {
        val big = syntheticLibrary(50_000)
        val make = com.markfoundry.gallery.bestTimeMs { StatsCompute.of(big, ist, now) }
        val keyed = com.markfoundry.gallery.bestTimeMs { StatsKey.of(big, ist, 0, today) }
        assertTrue("StatsCompute.of took $make ms", make < 1_500)
        assertTrue("StatsKey.of took $keyed ms", keyed < 400)
    }

    private fun syntheticLibrary(n: Int): List<MediaItem> = com.markfoundry.gallery.syntheticLibrary(n)

    @Suppress("unused")
    private fun unused(s: LibraryStats) = s
}
