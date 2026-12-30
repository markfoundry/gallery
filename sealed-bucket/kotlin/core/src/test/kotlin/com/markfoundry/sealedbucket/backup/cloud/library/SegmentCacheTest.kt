package com.markfoundry.sealedbucket.backup.cloud.library

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The saved index segments (design sections 3.1 and 4): sealed bytes exactly as fetched, dropped when the bucket stops listing them or their size changes. */
class SegmentCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root by lazy { File(tmp.newFolder(), SegmentCache.ROOT) }
    private var free = 10L * 1024 * 1024 * 1024

    private fun cache(stamp: String = "s1") = SegmentCache(root, stamp) { free }

    private fun name(n: Int) = "%032x".format(n)

    private fun bytes(n: Int, size: Int = 3000) = Random(n).nextBytes(size)

    private fun files(): Map<String, ByteArray> = File(root, "x").listFiles()?.filter { it.isFile }?.associate { it.name to it.readBytes() } ?: emptyMap()

    @Test
    fun aSegmentIsKeptByteForByteAsFetchedAndFoundBySizeAndName() {
        val c = cache()
        val all = (1..5).associate { name(it) to bytes(it, 1000 + it) }
        for ((n, b) in all) assertTrue(c.save(n, b))
        assertEquals("exactly what was given, nothing added and nothing changed", all.keys, files().keys)
        for ((n, b) in all) {
            assertArrayEquals(b, files().getValue(n))
            assertArrayEquals(b, c.read(n))
            assertTrue(c.has(n, b.size.toLong()))
            assertFalse("another size is another object", c.has(n, b.size + 1L))
        }
        assertEquals(all.keys, c.saved())
        assertEquals(all.values.sumOf { it.size.toLong() }, c.bytes())
        assertNull(c.read(name(99)))
        assertFalse(c.has(name(99), 10))
        // A later run of the app reads the same copies.
        assertArrayEquals(all.getValue(name(3)), cache().read(name(3)))
    }

    @Test
    fun aCopyIsWrittenBesideAndRenamedSoAKillLeavesNothingHalfWritten() {
        val c = cache()
        assertTrue(c.save(name(1), bytes(1)))
        // A kill in the middle of a write left a cut copy beside: it is no segment, is never read, and goes at the next start.
        val cut = File(root, "x/${name(2)}.7.tmp").also { it.writeBytes(bytes(2, 10)) }
        assertNull(c.read(name(2)))
        assertFalse(c.has(name(2), 10))
        assertEquals(setOf(name(1)), c.saved())
        cache().read(name(1))
        assertFalse("swept at the next start", cut.exists())
        assertEquals(setOf(name(1)), files().keys)
        // Writing over a name replaces it whole.
        assertTrue(c.save(name(1), bytes(5, 500)))
        assertArrayEquals(bytes(5, 500), c.read(name(1)))
        assertEquals("no .tmp left behind", setOf(name(1)), files().keys)
    }

    @Test
    fun aCopyTheBucketNoLongerListsOrThatChangedSizeIsRemovedFromTheDisk() {
        val c = cache()
        for (n in 1..5) c.save(name(n), bytes(n, 100 * n))
        // 1 is still listed, 2 changed size, 3 is not listed, 4 is listed, 5 is not.
        c.retain(mapOf(name(1) to 100L, name(2) to 999L, name(4) to 400L, name(6) to 5L))
        assertEquals("gone from the disk, not only from a list", setOf(name(1), name(4)), files().keys)
        assertTrue(c.has(name(1), 100))
        assertNull(c.read(name(2)))
        assertNull(c.read(name(3)))
    }

    @Test
    fun aDifferentStampDropsEverythingAndTheSameOneKeepsIt() {
        val c = cache("stamp-a")
        for (n in 1..3) c.save(name(n), bytes(n))
        c.remember(SegmentCache.Manifest(listOf(name(1) to 3000L), 0, 5))
        assertEquals("the same key and place: kept", setOf(name(1), name(2), name(3)), cache("stamp-a").saved())
        assertNotNull(cache("stamp-a").manifest())
        val other = cache("stamp-b")
        assertEquals("another key or place: nothing of the other is read", emptySet<String>(), other.saved())
        assertNull(other.read(name(1)))
        assertNull(other.manifest()?.takeIf { it.names.isNotEmpty() })
        assertEquals(emptyMap<String, ByteArray>(), files())
        // And the first stamp's copies are not back.
        assertEquals(emptySet<String>(), cache("stamp-a").saved())
    }

    @Test
    fun aListFileThatIsDamagedOrOfAnotherFormIsNoListAndTheCopiesItGovernedStayUnderTheSameStamp() {
        val c = cache()
        c.save(name(1), bytes(1))
        c.remember(SegmentCache.Manifest(listOf(name(1) to 3000L), 2, 9))
        val manifest = File(root, "list.json")
        val damage = listOf("", "not json", "{}", """{"stamp":"s1","at":1,"strays":0,"names":[["../etc",1]]}""", """{"stamp":"s1","at":1,"strays":0,"names":"x"}""", "x".repeat(4 * 1024 * 1024 + 1))
        for (damaged in damage) {
            manifest.writeText(damaged)
            val again = cache()
            assertNull(damaged.take(40), again.manifest()?.takeIf { it.savedAtMs != 0L || it.names.isNotEmpty() })
            assertEquals("the copies stay, to be listed again: ${damaged.take(40)}", setOf(name(1)), again.saved())
            c.remember(SegmentCache.Manifest(listOf(name(1) to 3000L), 2, 9))
        }
        // With the stamp file gone too nothing says whose they are: they go.
        manifest.writeText("not json")
        File(root, "stamp").delete()
        assertEquals(emptySet<String>(), cache().saved())
        // And another stamp drops them whatever the list file says.
        cache().save(name(2), bytes(2))
        manifest.writeText("not json")
        assertEquals(emptySet<String>(), cache("s2").saved())
    }

    @Test
    fun theListAndTheNewFieldsAreRememberedAndAnUnknownNameInThemIsNoList() {
        val c = cache()
        assertTrue(c.remember(SegmentCache.Manifest(listOf(name(1) to 3000L), 0, 9, cut = true, tooBig = mapOf(name(2) to 1234L))))
        val m = cache().manifest()!!
        assertTrue(m.cut)
        assertEquals(mapOf(name(2) to 1234L), m.tooBig)
        assertFalse(SegmentCache.Manifest(emptyList(), 0, 0).cut)
        File(root, "list.json").writeText("""{"v":1,"stamp":"s1","at":1,"strays":0,"names":[],"big":[["../x",1]]}""")
        assertNull(cache().manifest()?.takeIf { it.savedAtMs != 0L })
    }

    @Test
    fun twoCachesOfOneProcessOverOneFolderNeverBreakTheOthersWrites() {
        // The library screen's and a restore's: one saves and remembers while the other starts (and sweeps) and remembers too.
        val a = cache()
        a.saved()
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val writer = Thread {
            repeat(300) { i ->
                if (!a.save(name(i % 8), bytes(i, 2000))) failures.incrementAndGet()
                if (!a.remember(SegmentCache.Manifest(listOf(name(i % 8) to 2000L), 0, 1000L + i))) failures.incrementAndGet()
            }
        }
        val other = Thread {
            repeat(300) { i ->
                val b = cache()
                b.saved()
                b.retain((0 until 8).associate { name(it) to 2000L })
                if (!b.remember(SegmentCache.Manifest(listOf(name(1) to 2000L), 1, 5000L + i))) failures.incrementAndGet()
            }
        }
        writer.start()
        other.start()
        writer.join()
        other.join()
        assertEquals("every write took", 0, failures.get())
        assertNotNull("the list file is whole", cache().manifest()?.takeIf { it.savedAtMs > 0 })
        assertTrue("no half-written file is left", root.walkTopDown().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun theLastListingIsRememberedInTheBucketsOrderWithItsAgeAndItsStrays() {
        val c = cache()
        assertNull("nothing listed yet: no age", c.manifest()?.takeIf { it.savedAtMs != 0L })
        // Not in name order: the bucket's order is kept (a merge reads the segments in it).
        val order = listOf(name(30) to 10L, name(2) to 20L, name(255) to 30L, name(2) to 20L)
        assertTrue(c.remember(SegmentCache.Manifest(order, 4, 1_800_000_000_123L)))
        val m = cache().manifest()!!
        assertEquals(order, m.names)
        assertEquals(4, m.strays)
        assertEquals(1_800_000_000_123L, m.savedAtMs)
        assertEquals("written beside and renamed", setOf("list.json", "stamp"), root.listFiles()!!.filter { it.isFile }.map { it.name }.toSet())
    }

    @Test
    fun aWriteThatFailsLeavesTheOlderCopyWhole() {
        val c = cache()
        assertTrue(c.save(name(1), bytes(1)))
        // The folder cannot be written now: the write cannot start, and the copy that was there is not touched.
        val dir = File(root, "x")
        assertTrue(dir.setWritable(false))
        try {
            assertFalse(c.save(name(1), bytes(2, 4000)))
            assertArrayEquals(bytes(1), c.read(name(1)))
        } finally {
            dir.setWritable(true)
        }
        assertTrue(c.save(name(1), bytes(2, 4000)))
        assertArrayEquals(bytes(2, 4000), c.read(name(1)))
    }

    @Test
    fun nothingNewIsKeptWhenThePhoneIsLowOnRoomOrTheCopyIsTooBigOrWritingFails() {
        val c = cache()
        free = SegmentCache.MIN_FREE_BYTES - 1
        assertFalse(c.save(name(1), bytes(1)))
        assertEquals(emptyMap<String, ByteArray>(), files())
        free = 10L * 1024 * 1024 * 1024
        assertFalse("not a segment of ours", c.save(name(2), ByteArray(SegmentCache.MAX_SEGMENT + 1)))
        assertTrue(c.save(name(3), ByteArray(SegmentCache.MAX_SEGMENT)))
        // A file where the folder should be: the write fails and says so, and leaves nothing.
        val other = File(tmp.newFolder(), SegmentCache.ROOT)
        val blocked = SegmentCache(other, "s1") { free }
        blocked.saved()
        File(other, "x").deleteRecursively()
        File(other, "x").writeText("in the way")
        assertFalse(blocked.save(name(4), bytes(4)))
        assertEquals(emptyList<String>(), other.walkTopDown().filter { it.isFile && it.name != "list.json" && it.name != "stamp" && it.name != "x" }.map { it.name }.toList())
    }

    @Test
    fun onlyASegmentsOwnNameEverTouchesTheDisk() {
        val c = cache()
        for (bad in listOf("", "../" + "a".repeat(29), "A".repeat(32), "a".repeat(31), "a".repeat(33), "g".repeat(32), "a".repeat(32) + ".tmp", "a/" + "a".repeat(30))) {
            assertFalse(bad, c.save(bad, bytes(1)))
            assertNull(bad, c.read(bad))
            assertFalse(bad, c.has(bad, 3000))
            c.drop(bad)
        }
        assertEquals(emptyMap<String, ByteArray>(), files())
        assertEquals(emptyList<String>(), root.walkTopDown().filter { it.isFile && it.name != "list.json" && it.name != "stamp" }.map { it.path }.toList())
    }

    @Test
    fun lanesWritingAtOnceLeaveEveryCopyWholeAndNoTemporaryFile() {
        val c = cache()
        val all = (1..64).associate { name(it) to bytes(it, 5000) }
        val threads = all.entries.chunked(16).map { part -> Thread { part.forEach { (n, b) -> c.save(n, b) } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(all.keys, files().keys)
        for ((n, b) in all) assertArrayEquals(b, files().getValue(n))
    }

    @Test
    fun clearRemovesEverythingAndTheCacheIsUsableAgain() {
        val c = cache()
        for (n in 1..3) c.save(name(n), bytes(n))
        c.remember(SegmentCache.Manifest(listOf(name(1) to 3000L), 0, 7))
        c.clear()
        assertFalse(root.exists())
        assertEquals(emptySet<String>(), c.saved())
        assertTrue(c.save(name(9), bytes(9)))
        assertArrayEquals(bytes(9), c.read(name(9)))
        SegmentCache.forget(root)
        assertFalse(root.exists())
    }
}
