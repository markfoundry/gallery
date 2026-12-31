package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The merge and the packed rows on their own (no bucket): the folding, the sort, the replaced segments, the marks and what the columns weigh. */
class IndexMergeTest {
    private fun e(n: Int, name: String = "IMG_$n.jpg", folder: String = "DCIM/", taken: Long = 100L + n, mod: Long = 10L, at: Long = 1L, sha: String? = LibraryKit.sha("h$n"), rebuilt: Boolean = false, isPrivate: Boolean = false, id: String = LibraryKit.id(n)) =
        LibraryKit.entry(n, name = name, folder = folder, taken = taken, mod = mod, at = at, sha = sha, rebuilt = rebuilt, isPrivate = isPrivate, id = id)

    private class Plains(val byName: Map<String, ByteArray>) {
        fun merge(names: List<String> = byName.keys.sorted(), strays: Int = 0, lost: Set<String> = emptySet(), privateFolder: (String) -> Boolean = { false }, privateMarks: (() -> Set<String>)? = null) =
            IndexMerge.build(names, { byName[it] }, strays, lost, privateFolder, privateMarks)
    }

    private fun build(names: List<String>, byName: Map<String, ByteArray>) = IndexMerge.build(names, { byName[it] }, 0, emptySet(), { false })

    private fun bucket(vararg segs: Triple<Int, List<CloudEntry>, List<Int>>): Plains =
        Plains(segs.withIndex().associate { (i, s) -> LibraryKit.name(i + 1) to LibraryKit.plain(s.first, s.second, s.third) })

    private fun seg(seq: Int, vararg entries: CloudEntry, replaces: List<Int> = emptyList()) = Triple(seq, entries.toList(), replaces)

    private fun ids(rows: LibraryRows) = (0 until rows.size).map { rows.id(it) }

    /** A bucket whose segments are given as their lines, so a test can put a format 2 line beside the entries. */
    private fun lines(vararg segs: Pair<Int, List<String>>, replaces: Map<Int, List<Int>> = emptyMap()): Plains = Plains(
        segs.withIndex().associate { (i, s) ->
            val header = """{"seg":1,"seq":${s.first},"replaces":${replaces[s.first].orEmpty()}}"""
            LibraryKit.name(i + 1) to (listOf(header) + s.second).joinToString("\n").toByteArray()
        },
    )

    private fun del(n: Int, at: Long, pa: Long = at) = """{"v":2,"k":"del","id":"${LibraryKit.id(n)}","at":$at,"pa":$pa}"""

    @Test
    fun anIdALaterTombstoneDecidesIsNoRowNoCopyAndNoHolderWhateverSegmentHoldsTheTombstone() {
        val bytes = LibraryKit.sha("the same bytes")
        // 1 and 2 are one file written twice (2 shows, 1 is its older copy); 3 is another photo.
        val a1 = e(1, name = "A.jpg", mod = 5, at = 10, sha = bytes).copy(size = 777)
        val a2 = e(2, name = "A.jpg", mod = 30, at = 11, sha = bytes).copy(size = 777)
        val other = e(3, at = 12)
        val plain = lines(1 to listOf(a1, a2, other).map { it.toJson() })
        assertEquals(2, plain.merge().rows.size)
        // The tombstone of the row shown is listed before the entries' segment as well as after it: the order of reading decides nothing.
        for (first in listOf(true, false)) {
            val entries = 1 to listOf(a1, a2, other).map { it.toJson() }
            val tomb = 2 to listOf(del(2, at = 12))
            val built = (if (first) lines(tomb, entries) else lines(entries, tomb)).merge()
            assertEquals(mapOf(LibraryKit.id(2) to 12L), built.deleted.mapValues { it.value.atMs })
            assertEquals("the older copy is the row now, the deleted write is neither a row nor a copy", listOf(0, 0), listOf(a1, other).map { built.rows.olderCount(built.rows.indexOf(it.id)) })
            assertEquals(-1, built.rows.indexOf(a2.id))
            assertEquals(setOf(a1.id, other.id), built.rows.everyWhere().map { it.id }.toSet())
            assertEquals("its bytes are not counted either", 2, built.rows.entryCount)
            assertEquals("a tombstone is neither damage nor a line this reader skips", 0, built.stats.badLines + built.stats.newer)
        }
    }

    @Test
    fun aTieGoesToTheEntryAndARebuiltEntryLaterThanTheTombstoneKeepsTheItem() {
        val full = e(1, at = 10)
        val rebuilt = e(1, name = "IMG_", sha = null, at = 20, rebuilt = true)
        // Equal to the entry's `at`: live. Later than the full entry and earlier than the rebuilt one: live, with the full entry shown.
        assertEquals(1, lines(1 to listOf(full.toJson(), del(1, at = 10))).merge().rows.size)
        val kept = lines(1 to listOf(full.toJson(), rebuilt.toJson(), del(1, at = 15))).merge()
        assertEquals(emptySet<String>(), kept.deleted.keys)
        assertEquals(1, kept.rows.size)
        // One past the latest of every entry: deleted.
        assertEquals(0, lines(1 to listOf(full.toJson(), rebuilt.toJson(), del(1, at = 21))).merge().rows.size)
    }

    @Test
    fun aDamagedTombstoneAndOneInAReplacedSegmentDeleteNothingAndALineOfALaterKindIsCounted() {
        val a = e(1, at = 10)
        val damaged = lines(1 to listOf(a.toJson(), del(1, at = 50, pa = 49), """{"v":2,"k":"later","id":"${a.id}"}""", """{"v":3}""")).merge()
        assertEquals(1, damaged.rows.size)
        assertEquals(1, damaged.stats.badLines)
        assertEquals(1, damaged.stats.damagedTombstones)
        assertEquals(2, damaged.stats.newer)
        val replaced = lines(1 to listOf(a.toJson()), 2 to listOf(del(1, at = 50)), 3 to listOf(e(2).toJson()), replaces = mapOf(3 to listOf(2))).merge()
        assertEquals("the tombstone's segment is not read", 2, replaced.rows.size)
        assertEquals(emptySet<String>(), replaced.deleted.keys)
    }

    @Test
    fun anEntryMadeFromAnObjectsOwnRecordNeverBringsADeletedIdBack() {
        val a = e(1, at = 10)
        val plain = lines(1 to listOf(a.toJson(), e(2).toJson(), del(1, at = 50)))
        val record = e(1, name = "IMG_", sha = null, at = 60, rebuilt = true)
        val built = IndexMerge.build(plain.byName.keys.sorted(), { plain.byName[it] }, 0, emptySet(), { false }, extra = listOf(record, e(3, sha = null, rebuilt = true)))
        assertEquals(setOf(LibraryKit.id(2), LibraryKit.id(3)), built.rows.everyWhere().map { it.id }.toSet())
    }

    @Test
    fun rowsAreNewestFirstWithNoDateLastAndTheIdBreaksATie() {
        val b = bucket(seg(1, e(1, taken = 50), e(2, taken = 0), e(3, taken = 90), e(4, taken = 50), e(5, taken = 0), e(6, taken = -7)))
        val rows = b.merge().rows
        // 90, then 50 (two of them, the smaller id first), then a date before 1970, then the two with no date (the smaller id first).
        val tied50 = listOf(LibraryKit.id(1), LibraryKit.id(4)).sorted()
        val tied0 = listOf(LibraryKit.id(2), LibraryKit.id(5)).sorted()
        assertEquals(listOf(LibraryKit.id(3)) + tied50 + listOf(LibraryKit.id(6)) + tied0, ids(rows))
        assertEquals(listOf(90L, 50L, 50L, -7L, 0L, 0L), (0 until rows.size).map { rows.takenMs(it) })
    }

    @Test
    fun theSameFolderNameAndBytesAreOneRowWithTheNewestCopyShownAndTheOthersOlder() {
        // Four writes of the same bytes as A.jpg in DCIM/ (its time changed and it was sent again); the same name in another folder, and another name
        // in the same folder, are other files even with those bytes.
        val bytes = LibraryKit.sha("the same bytes")
        val a1 = e(1, name = "A.jpg", mod = 5, at = 9, sha = bytes).copy(size = 777)
        val a2 = e(2, name = "A.jpg", mod = 30, at = 1, sha = bytes).copy(size = 777) // the newest `mod`
        val a3 = e(3, name = "A.jpg", mod = 30, at = 2, sha = bytes).copy(size = 777) // the same `mod`, the later `at`: this one shows
        val a4 = e(4, name = "A.jpg", mod = 30, at = 2, sha = bytes).copy(size = 777) // the same `mod` and `at`: the smaller id shows
        val other = e(5, name = "A.jpg", folder = "Pictures/", sha = bytes).copy(size = 777)
        val same = e(6, name = "B.jpg", sha = bytes).copy(size = 777)
        val b = bucket(seg(1, a1, a2, a3), seg(2, a4, other, same))
        val built = b.merge()
        val rows = built.rows
        assertEquals(3, rows.size)
        assertEquals(6, rows.entryCount)
        val shown = listOf(a3, a4).minByOrNull { it.id }!!
        val row = rows.indexOf(shown.id)
        assertEquals(3, rows.olderCount(row))
        assertEquals(setOf(0, 0), setOf(rows.olderCount(rows.indexOf(other.id)), rows.olderCount(rows.indexOf(same.id))))
        assertEquals("an older copy is no row", -1, rows.indexOf(a1.id))
        assertEquals(-1, rows.indexOf(a2.id))
        val where = built.rows.olderWhere(row)
        // Newest `mod`, then the later `at`, then the smaller id: a2 (mod 30, at 1) comes after the shown one's twin, and a1 (mod 5) last.
        assertEquals(listOf(listOf(a3, a4).maxByOrNull { it.id }!!.id, a2.id, a1.id), where.map { it.id })
        assertEquals(listOf(a1, a2, a3, a4, other, same).sumOf { it.size }, rows.entryBytes)
    }

    @Test
    fun twoDifferentPhotosWithOneFolderAndNameAreTwoRowsAndNeverOneBehindTheOther() {
        // IMG_0001.jpg twice in DCIM/Camera/, uploaded at different times (two phones, or a counter that started again): other bytes, so other photos.
        val first = e(1, name = "IMG_0001.jpg", folder = "DCIM/Camera/", taken = 1_000, mod = 1_000, at = 5)
        val second = e(2, name = "IMG_0001.jpg", folder = "DCIM/Camera/", taken = 9_000, mod = 9_000, at = 50)
        val rows = bucket(seg(1, first), seg(2, second)).merge().rows
        assertEquals("each photo is a row of its own", listOf(second.id, first.id), ids(rows))
        assertEquals(listOf(0, 0), listOf(rows.olderCount(0), rows.olderCount(1)))
        // Exactly the same size too (two shots of one scene): the size says nothing, only the bytes do.
        val sameSize = bucket(seg(1, first.copy(size = 4_000), second.copy(size = 4_000))).merge().rows
        assertEquals("the same folder, name and size and other bytes: two photos", 2, sameSize.size)
        // The same bytes at another size cannot be (a hash names one length), and is never folded on the hash alone.
        val odd = bucket(seg(1, first, second.copy(sha256 = first.sha256))).merge().rows
        assertEquals(2, odd.size)
    }

    @Test
    fun anEntryWithNoHashIsNeverTakenForACopyOfAnother() {
        // Nothing says what its bytes are (rebuilt from the object's block, or found again after a lost ledger): the same folder, name and size prove nothing.
        val full = e(1, name = "A.jpg", mod = 30).copy(size = 500)
        val rebuilt = e(2, name = "A.jpg", mod = 20, sha = null, rebuilt = true).copy(size = 500)
        val found = e(3, name = "A.jpg", mod = 10, sha = null).copy(size = 500)
        val rows = bucket(seg(1, full, rebuilt, found)).merge().rows
        assertEquals(3, rows.size)
        assertEquals(setOf(full.id, rebuilt.id, found.id), ids(rows).toSet())
        // A hash that is no hash (not 64 lower-case hex) is none.
        val bad = bucket(seg(1, full.copy(sha256 = "zz"), e(4, name = "A.jpg", sha = "zz").copy(size = 500))).merge().rows
        assertEquals(2, bad.size)
    }

    @Test
    fun aSegmentAnotherOneReplacesIsNotReadAndLeavesNoGap() {
        val old1 = e(1, name = "OLD1.jpg")
        val old2 = e(2, name = "OLD2.jpg")
        val merged = e(3, name = "NEW.jpg")
        // Segment 3 stands in for 1 and 2 (and says it replaces itself and a number that is not there: neither matters).
        val b = bucket(seg(1, old1, e(7, id = "x"), replaces = emptyList()), seg(2, old2), seg(3, merged, replaces = listOf(1, 2, 3, 40)))
        val built = build(b.byName.keys.sorted(), b.byName)
        assertEquals(listOf(merged.id), ids(built.rows))
        assertEquals("1 and 2 are replaced, not gaps", 0, built.stats.gaps)
        assertEquals("the damaged line of a segment that is replaced is not counted", 0, built.stats.badLines)
        assertEquals(3, built.stats.maxSeq)
        assertEquals(0, built.stats.unreadable)
        // The same buckets without the replacing segment hold all three, and the missing numbers are gaps again.
        val without = build(listOf(LibraryKit.name(1), LibraryKit.name(2)), b.byName)
        assertEquals(2, without.rows.size)
        assertEquals(0, without.stats.gaps)
        assertEquals(1, build(listOf(LibraryKit.name(2)), b.byName).stats.gaps)
    }

    @Test
    fun aSegmentThatReplacesOnlyItselfIsStillRead() {
        val b = bucket(seg(1, e(1), replaces = listOf(1)))
        val built = b.merge()
        assertEquals(1, built.rows.size)
        assertEquals(0, built.stats.gaps)
    }

    @Test
    fun aNumberFarBeyondTheOthersIsAGapCountNotAListOfBillions() {
        val b = bucket(seg(1, e(1)), seg(Int.MAX_VALUE, e(2)))
        val built = b.merge()
        assertEquals(Int.MAX_VALUE - 2, built.stats.gaps)
        assertEquals(Int.MAX_VALUE, built.stats.maxSeq)
        assertEquals(2, built.rows.size)
    }

    @Test
    fun theFirstListedOfEqualWritesStaysAndAFullEntryAlwaysBeatsARebuiltOne() {
        val first = e(1, name = "FIRST.jpg", at = 5)
        val second = e(1, name = "SECOND.jpg", at = 5)
        val b = bucket(seg(1, first), seg(2, second))
        val names = listOf(LibraryKit.name(1), LibraryKit.name(2))
        val inOrder = build(names, b.byName)
        val reversed = build(names.reversed(), b.byName)
        // Which one is read from is the first listed: the segment each row points at is 0 in both.
        assertEquals(0, inOrder.rows.where(first.id)!!.seg)
        assertEquals(0, reversed.rows.where(first.id)!!.seg)
        assertEquals(LibraryKit.name(1), inOrder.rows.segNames[0])
        assertEquals(LibraryKit.name(2), reversed.rows.segNames[0])
        // A later write wins, a rebuilt one does not, however late.
        val later = e(2, name = "LATER.jpg", at = 9)
        val rebuilt = e(2, name = "REBUILT.jpg", at = 99, rebuilt = true, sha = null)
        val c = bucket(seg(1, later), seg(2, rebuilt))
        val built = c.merge()
        assertEquals(0, built.rows.where(later.id)!!.seg)
        // Only rebuilt ones: the latest of them.
        val r1 = e(3, at = 1, rebuilt = true, sha = null)
        val r2 = e(3, at = 2, rebuilt = true, sha = null)
        assertEquals(1, bucket(seg(1, r1), seg(2, r2)).merge().rows.where(r1.id)!!.seg)
    }

    @Test
    fun theHashComesFromTheLatestWriteThatHasOneAndIsFoundAgainThroughItsSegment() {
        val withHash = e(1, at = 3, sha = LibraryKit.sha("old"))
        val latest = e(1, at = 8, sha = null)
        val newerHash = e(1, at = 5, sha = LibraryKit.sha("newer"))
        val b = bucket(seg(1, withHash), seg(2, latest), seg(3, newerHash))
        val where = b.merge().rows.where(withHash.id)!!
        assertEquals("the newest write is in segment 2", 1, where.seg)
        assertEquals("the latest hash is in segment 3", 2, where.hashSeg)
        // An entry with no hash anywhere has none to look for.
        assertEquals(-1, bucket(seg(1, e(2, sha = null))).merge().rows.where(LibraryKit.id(2))!!.hashSeg)
    }

    @Test
    fun aFolderMarkedOrUnmarkedAfterTheMergeCountsAtTheNextLook() {
        // Rows by date: 2 (Secret/), 3 (DCIM/, private when the backup ran), 1 (Secret/), 4 (DCIM/): slot order is not row order.
        val b = bucket(seg(1, e(1, folder = "Secret/", taken = 100), e(2, folder = "Secret/", taken = 400), e(3, folder = "DCIM/", taken = 300, isPrivate = true), e(4, folder = "DCIM/", taken = 50)))
        var marked = emptySet<String>()
        fun privateOf(rows: LibraryRows) = (1..4).filter { rows.isPrivate(rows.indexOf(LibraryKit.id(it))) }.toSet()
        // The store's set asked at each look (no change signal), and the store's set given (each folder looked up once per change).
        val counted = ArrayList<String>()
        val perCall = b.merge(privateFolder = { counted += it; it in marked }).rows
        val perChange = b.merge(privateFolder = { throw AssertionError("the set is asked instead") }, privateMarks = { marked }).rows
        for (rows in listOf(perCall, perChange, perCall.withOnPhone(listOf(LibraryKit.id(4))), perChange.withOnPhone(emptyList()))) {
            marked = emptySet()
            assertEquals("the backup's own mark stays a reason", setOf(3), privateOf(rows))
            marked = setOf("Secret/")
            assertEquals("marked while the list is open: private at the next look", setOf(1, 2, 3), privateOf(rows))
            marked = setOf("DCIM/")
            assertEquals("unmarked: sharp again; another folder marked", setOf(3, 4), privateOf(rows))
            marked = emptySet()
            assertEquals(setOf(3), privateOf(rows))
        }
        assertTrue("a row the backup marked asks nothing", counted.isNotEmpty() && counted.all { it == "Secret/" || it == "DCIM/" })
    }

    @Test
    fun aMillionLooksAtAHundredThousandRowsInFiveThousandFoldersAreQuickAndSmall() {
        val n = 100_000
        val folders = 5_000
        val b = Plains(
            (0 until n / 256 + 1).associate { s ->
                LibraryKit.name(s + 1) to LibraryKit.plain(s + 1, (s * 256 until minOf(n, (s + 1) * 256)).map { e(it + 1, folder = "Folder ${it % folders}/", taken = 1_000L + it) })
            },
        )
        class Counted(val inner: Set<String>) : Set<String> by inner {
            var asked = 0
            override fun contains(element: String): Boolean = inner.contains(element).also { asked++ }
        }
        var marks = Counted(setOf("Folder 7/"))
        val rows = b.merge(privateMarks = { marks }).rows
        assertEquals(n, rows.size)
        assertTrue("the rows weigh ${rows.memoryBytes} bytes", rows.memoryBytes < 16L * 1024 * 1024)
        val started = System.nanoTime()
        var private = 0
        repeat(10) { for (i in 0 until n) if (rows.isPrivate(i)) private++ }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(10 * n / folders, private)
        assertEquals("one look-up per folder for a whole set of marks", folders, marks.asked)
        assertTrue("a million looks took $ms ms", ms < 2_000)
        // A change of the marks: looked up again once per folder, and it counts at once.
        marks = Counted(setOf("Folder 7/", "Folder 8/"))
        assertEquals(2 * n / folders, (0 until n).count { rows.isPrivate(it) })
        assertEquals(folders, marks.asked)
        // Without the set (a store's own look-up each time): still well inside the bound.
        var marked = setOf("Folder 7/")
        val perCall = b.merge(privateFolder = { it in marked }).rows
        val again = System.nanoTime()
        repeat(10) { for (i in 0 until n) perCall.isPrivate(i) }
        assertTrue("a million looks, each asking the store, took ${(System.nanoTime() - again) / 1_000_000} ms", (System.nanoTime() - again) / 1_000_000 < 2_000)
        marked = emptySet()
        assertEquals(0, (0 until n).count { perCall.isPrivate(it) })
    }

    @Test
    fun lostObjectsAreMarkedOnTheirRowAndCountedForEveryCopy() {
        val newest = e(1, name = "A.jpg", mod = 9)
        val older = e(2, name = "A.jpg", mod = 1, sha = newest.sha256).copy(size = newest.size)
        val b = bucket(seg(1, newest, older, e(3)))
        val built = b.merge(lost = setOf(newest.id, older.id, LibraryKit.id(99), "not an id", LibraryKit.id(3).uppercase()))
        assertEquals("the two that are in the list", 2, built.lost)
        val rows = built.rows
        assertTrue(rows.lost(rows.indexOf(newest.id)))
        assertFalse(rows.lost(rows.indexOf(LibraryKit.id(3))))
    }

    @Test
    fun anIdIsFoundExactlyAndNothingElseIs() {
        val b = bucket(seg(1, *(1..300).map { e(it) }.toTypedArray()))
        val rows = b.merge().rows
        for (n in 1..300) assertEquals(LibraryKit.id(n), rows.id(rows.indexOf(LibraryKit.id(n))))
        assertEquals(-1, rows.indexOf(LibraryKit.id(301)))
        assertEquals(-1, rows.indexOf(LibraryKit.id(5).uppercase()))
        assertEquals(-1, rows.indexOf(LibraryKit.id(5).dropLast(1)))
        assertEquals(-1, rows.indexOf(""))
        assertEquals(-1, LibraryRows.EMPTY.indexOf(LibraryKit.id(1)))
    }

    @Test
    fun onPhoneMarksExactlyTheFilesGivenAndLeavesTheRowsAsTheyWere() {
        val b = bucket(seg(1, e(1), e(2), e(3)))
        val rows = b.merge().rows
        val marked = rows.withOnPhone(listOf(LibraryKit.id(2), LibraryKit.id(99)))
        assertEquals(listOf(false, true, false), (1..3).map { marked.onPhone(marked.indexOf(LibraryKit.id(it))) })
        assertEquals("the first rows are not changed", listOf(false, false, false), (1..3).map { rows.onPhone(rows.indexOf(LibraryKit.id(it))) })
        val again = marked.withOnPhone(listOf(LibraryKit.id(3)))
        assertEquals(listOf(false, false, true), (1..3).map { again.onPhone(again.indexOf(LibraryKit.id(it))) })
        assertEquals(ids(rows), ids(again))
    }

    @Test
    fun theColumnsHoldNoObjectPerRowAndWeighWhatTheySay() {
        val n = 20_000
        val b = Plains(
            (0 until n / 256 + 1).associate { s ->
                LibraryKit.name(s + 1) to LibraryKit.plain(s + 1, (s * 256 until minOf(n, (s + 1) * 256)).map { e(it + 1, name = "IMG_${it + 1}.jpg", taken = 1_000L + it) })
            },
        )
        val rows = b.merge().rows
        assertEquals(n, rows.size)
        // Every field is a number, a primitive array or the few shared strings: nothing that grows with an object per row.
        var arrays = 0L
        for (f in PackedRows::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }) {
            f.isAccessible = true
            val v = f.get(rows)
            when (v) {
                is Int, is Long -> Unit
                is ByteArray, is IntArray, is LongArray -> arrays += java.lang.reflect.Array.getLength(v) * (when (v) { is ByteArray -> 1L; is IntArray -> 4L; else -> 8L })
                is Array<*> -> assertTrue("${f.name} holds strings, and few", v.all { it is String } && v.size < 1000)
                // One object for the whole list (the rows' distinct folders and how to ask the marks), not one a row; it counts its own bytes.
                is FolderMarks -> assertEquals("marks", f.name)
                else -> throw AssertionError("${f.name} is a ${v?.javaClass}: a column must be a primitive array")
            }
        }
        assertTrue("memoryBytes counts every array (${rows.memoryBytes} against $arrays)", rows.memoryBytes >= arrays && rows.memoryBytes - arrays < 100_000)
        assertTrue("about 81 bytes a row, not ${rows.memoryBytes / n}", rows.memoryBytes / n in 70..90)
    }
}
