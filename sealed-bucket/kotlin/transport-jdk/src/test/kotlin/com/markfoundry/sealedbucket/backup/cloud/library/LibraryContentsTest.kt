package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudRig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What a backup run reads of the bucket to skip files it holds (docs/CLOUD_BACKUP.md 13.14): the library's index, merged by the rules of version 1. */
class LibraryContentsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rig by lazy { CloudRig(tmp.newFolder()).also { it.writeRepo() } }

    @After
    fun stop() = rig.close()

    private fun e(n: Int, at: Long = n.toLong(), sha: String? = LibraryKit.sha("h$n"), rebuilt: Boolean = false, name: String = "IMG_$n.jpg", id: String = LibraryKit.id(n)) =
        LibraryKit.entry(n, at = at, sha = sha, rebuilt = rebuilt, name = name, id = id)

    @Test
    fun everyHashIsTheOneTheIndexMergeOfVersionOneKeeps() {
        LibraryBucket.put(
            rig, LibraryKit.name(1), 1,
            listOf(
                e(1), e(2, sha = null), e(3, at = 5, sha = LibraryKit.sha("old 3")), e(4), e(5, sha = null, rebuilt = true),
                // Two copies of one file (same folder and name, other ids): both are objects with bytes, so both are found.
                e(6, name = "IMG_same.jpg"), e(7, name = "IMG_same.jpg"),
            ),
        )
        LibraryBucket.put(
            rig, LibraryKit.name(2), 2,
            listOf(
                // Written again for a file found again: no hash, which must not erase the one before.
                e(1, at = 50, sha = null),
                // A later write with another hash wins.
                e(3, at = 9, sha = LibraryKit.sha("new 3")),
                // A full entry over a rebuilt one, and a rebuilt one over a full one: the hash of the full one stays.
                e(5, at = 60), e(4, at = 70, sha = null, rebuilt = true),
            ),
        )
        // A segment another one replaces is not read: its hash never counts.
        LibraryBucket.put(rig, LibraryKit.name(3), 3, listOf(e(8)))
        LibraryBucket.put(rig, LibraryKit.name(4), 4, listOf(e(9)), replaces = listOf(3))
        val map = rig.contents().read()!!
        val merged = rig.index().read().entries.filter { it.sha256 != null }
        assertEquals("one map entry for each hashed entry of the bucket's merge, and no other", merged.size, map.size)
        for (m in merged) assertEquals(m.id, listOf(m.id to m.size), map.holders(m.sha256!!))
        assertEquals(LibraryKit.sha("new 3"), merged.single { it.id == LibraryKit.id(3) }.sha256)
        assertTrue(map.holders(LibraryKit.sha("old 3")).isEmpty())
        assertTrue("an entry with no hash, or only a rebuilt one, is not there", map.holders(LibraryKit.sha("h2")).isEmpty())
        assertTrue("a replaced segment's entry is not there", map.holders(LibraryKit.sha("h8")).isEmpty())
        assertEquals(listOf(LibraryKit.id(1) to 1001L), map.holders(LibraryKit.sha("h1")))
    }

    @Test
    fun aRebuiltEntryThatCarriesAHashIsNeverAHolderAFileIsSkippedAgainst() {
        // An entry made again from a block and given a hash by a read-back (a writer that has it on): no full entry of that id.
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(e(1), e(2, rebuilt = true)))
        val map = rig.contents().read()!!
        assertEquals(listOf(LibraryKit.id(1) to 1001L), map.holders(LibraryKit.sha("h1")))
        assertTrue("a file skipped against it could never be vouched for", map.holders(LibraryKit.sha("h2")).isEmpty())
        assertEquals(1, map.size)
    }

    @Test
    fun aSecondRunFetchesOnlyTheSegmentsThatAreNewAndEachReadClosesItsSession() {
        for (k in 1..5) LibraryBucket.put(rig, LibraryKit.name(k), k, listOf(e(k)))
        assertEquals(5, rig.contents().read()!!.size)
        assertEquals(5, LibraryBucket.segmentGets(rig).size)
        rig.server.requests.clear()
        assertEquals(5, rig.contents().read()!!.size)
        assertEquals("the saved copies answer", 0, LibraryBucket.segmentGets(rig).size)
        LibraryBucket.put(rig, LibraryKit.name(6), 6, listOf(e(6)))
        rig.server.requests.clear()
        assertEquals(6, rig.contents().read()!!.size)
        assertEquals(listOf("x/" + LibraryKit.name(6)), LibraryBucket.segmentGets(rig).map { it.key })
        // The session is closed once it is read: nothing more can be asked through it.
        val reader = rig.reader()
        LibraryContents(reader, LibraryIndex(reader, rig.segmentCache(reader))).read()
        assertTrue(reader.closed)
    }

    @Test
    fun aClosedSessionOrABucketThatRefusesGivesNoMap() {
        LibraryBucket.put(rig, LibraryKit.name(1), 1, listOf(e(1)))
        val reader = rig.reader()
        reader.close()
        assertNull(LibraryContents(reader, LibraryIndex(reader, rig.segmentCache(reader))).read())
        // A bucket of another backup: its key object does not open to this phone's key.
        rig.server.objects["k"] = com.markfoundry.sealedbucket.net.FakeS3Server.Stored(com.markfoundry.sealedbucket.backup.cloud.CloudRepo.wrapMaster(rig.code, com.markfoundry.sealedbucket.backup.cloud.CloudRepo.newMaster()), emptyMap())
        assertNull(rig.contents().read())
    }
}
