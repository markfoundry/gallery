package com.markfoundry.gallery.freeup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Free up space for the bucket, the check (sealed-bucket/spec/CLOUD_DELETE.md 12.1, guards 2, 3 and 5 as the checker sees them): the real [FreeUpChecker]
 * over a [BucketCopyReader]. Only a whole copy whose entry's hash is the phone's original, with the photo unchanged in between, verifies an
 * item; every other answer keeps it with its reason.
 */
class BucketCopyReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val session = FakeBucketSession()
    private val dest = FakeBucketSession.DEST
    private val store by lazy { storeIn(tmp.root) }

    /** The object ids being deleted from the cloud, as the reader is told at each read and look (null: not known now). */
    private var leaving: Set<String>? = emptySet()

    private fun checker() = FreeUpChecker(store, lib, BucketCopyReader(dest, session) { leaving }, FreeUpRunning(), clock::now, inFull = false)

    /** A photo whose copy is in the bucket, its entry made of the same bytes. */
    private fun photo(id: Long, bytes: ByteArray = FakeLibrary.bytesOf(id)): FreeUpCandidate {
        val item = lib.add(id, bytes)
        val c = candidate(item, destPath = FakeBucketSession.pathOf(id))
        session.copies[c.record.destPath] = bytes.copyOf()
        return c
    }

    private fun stateOf(id: Long) = store.get(dest.target, id)?.state
    private fun whyOf(id: Long) = store.get(dest.target, id)?.why

    @Test
    fun aWholeCopyWithTheOriginalsHashVerifiesTheItemUnderTheBucketAndItsStamp() {
        val c = photo(1)
        val r = checker().check(listOf(c), CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        val rec = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.VERIFIED, rec.state)
        assertEquals(dest.stamp, rec.stamp)
        assertEquals("the copy's path stays the object's", FakeBucketSession.pathOf(1), rec.destPath)
        assertEquals(listOf(FakeBucketSession.pathOf(1)), session.verifies)
    }

    @Test
    fun aLongReadIsLeftForARunThatMayStartOneAndTheOthersAreCheckedFirst() {
        val small = photo(1, FakeLibrary.bytesOf(1, 64))
        val big = photo(2, FakeLibrary.bytesOf(2, 4_000))
        val other = photo(3, FakeLibrary.bytesOf(3, 64))
        val long = FreeUpChecker(store, lib, BucketCopyReader(dest, session) { leaving }, FreeUpRunning(), clock::now, inFull = true, longOver = 1_000)
        // Not in the foreground: the long read does not start, its record is not touched, and the check still ends for the others.
        val r = long.check(listOf(big, small, other), CheckControl(longReads = { false }))
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(1, r.waitingLong)
        assertEquals(listOf(FakeBucketSession.pathOf(1), FakeBucketSession.pathOf(3)), session.verifies)
        assertEquals(null, stateOf(2))
        // When it may: read after the others (here the only one left).
        val again = long.check(listOf(big, small, other), CheckControl())
        assertEquals(0, again.waitingLong)
        assertEquals(FreeUpState.VERIFIED, stateOf(2))
        assertEquals(FakeBucketSession.pathOf(2), session.verifies.last())
    }

    @Test
    fun guard3AnEntryWhoseHashIsNotTheOriginalsKeepsThePhoto() {
        val c = photo(1)
        // A copy uploaded from other bytes of the same size (say, with the place left out): the entry's hash is that file's.
        session.copies[c.record.destPath] = FakeLibrary.bytesOf(1).also { it[10] = (it[10] + 1).toByte() }
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpState.NO_MATCH, stateOf(1))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(1))
    }

    @Test
    fun guard3AnEntryWithNoChecksumKeepsThePhotoWithItsOwnReason() {
        val c = photo(1)
        session.answers[c.record.destPath] = BucketRead.NoHash
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.NO_CHECKSUM, whyOf(1))
        assertTrue("not offered to back up again: the copy is there", !FreeUpWhy.NO_CHECKSUM.backUpAgain)
    }

    @Test
    fun guard3AnEntryOfAnotherSizeKeepsThePhoto() {
        val c = photo(1)
        session.answers[c.record.destPath] = BucketRead.OtherSize(12)
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(1))
    }

    @Test
    fun guard5AHeadThatIsAnotherFilesKeepsThePhoto() {
        val c = photo(1)
        session.answers[c.record.destPath] = BucketRead.NotSame
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(1))
    }

    @Test
    fun noEntryOrNoObjectKeepsThePhoto() {
        val c = photo(1)
        session.copies.remove(c.record.destPath)
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.COPY_MISSING, whyOf(1))
    }

    @Test
    fun anAnswerThatIsNotKnownKeepsThePhoto() {
        val c = photo(1)
        session.answers[c.record.destPath] = BucketRead.NotChecked
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.COPY_NOT_CHECKED, whyOf(1))
    }

    @Test
    fun guard2ALedgerRowOfAnotherSizeOrTimeKeepsThePhoto() {
        val c = photo(1)
        val stale = c.copy(record = c.record.copy(modifiedMs = c.record.modifiedMs - 1000))
        checker().check(listOf(stale), CheckControl())
        assertEquals(FreeUpWhy.NOT_BACKED_UP_AS_NOW, whyOf(1))
        assertTrue("the bucket was not asked", session.verifies.isEmpty())
    }

    @Test
    fun guard2APhotoChangedWhileItsCopyWasCheckedKeepsThePhoto() {
        val c = photo(1)
        // The generation moves between the read of the original and the look after the bucket's answer.
        session.answers.clear()
        val real = session.copies.getValue(c.record.destPath)
        session.copies[c.record.destPath] = real
        lib.onOpen[1] = {}
        val before = lib.entries.getValue(1).row
        val checkerWithEdit = FreeUpChecker(store, lib, BucketCopyReader(dest, object : BucketSession by session {
            override fun verify(objectPath: String, size: Long, stop: () -> Boolean): BucketRead {
                lib.entries.getValue(1).row = before.copy(generation = before.generation + 1)
                return session.verify(objectPath, size, stop)
            }
        }) { leaving }, FreeUpRunning(), clock::now, inFull = false)
        checkerWithEdit.check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.PHOTO_CHANGED, whyOf(1))
    }

    @Test
    fun aPhotoWithABlankVolumeIsCheckedForABucket() {
        // The volume rules are a drive's: a bucket is never "on the same storage" as a photo.
        val item = lib.add(1, volume = "")
        val c = candidate(item, destPath = FakeBucketSession.pathOf(1))
        session.copies[c.record.destPath] = lib.bytes(1).copyOf()
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
    }

    @Test
    fun leavingAnUnmeteredNetworkEndsTheCheckAndVerifiesNothingMore() {
        val a = photo(1)
        val b = photo(2)
        session.meteredAfterVerifies = 1
        val r = checker().check(listOf(a, b), CheckControl())
        assertEquals(CheckEnd.DESTINATION_GONE, r.end)
        assertEquals(1, r.verified)
        assertEquals(null, stateOf(2))
    }

    @Test
    fun aStopOrALostNetworkDuringOneReadBackEndsTheCheckAndFilesNothingAsNotChecked() {
        for (lost in listOf(false, true)) {
            val c = photo(if (lost) 2 else 1)
            var stopNow = false
            // The read-back is cut part way: by Stop, or by the phone leaving the unmetered network.
            val cut = object : BucketSession by session {
                override fun verify(objectPath: String, size: Long, stop: () -> Boolean): BucketRead {
                    if (lost) session.metered = true else stopNow = true
                    return BucketRead.NotChecked
                }
            }
            val r = FreeUpChecker(store, lib, BucketCopyReader(dest, cut) { leaving }, FreeUpRunning(), clock::now, inFull = false).check(listOf(c), CheckControl(stop = { stopNow }))
            assertEquals("$lost", if (lost) CheckEnd.DESTINATION_GONE else CheckEnd.STOPPED, r.end)
            assertTrue("$lost", whyOf(c.item.id) != FreeUpWhy.COPY_NOT_CHECKED)
            session.metered = false
        }
    }

    @Test
    fun aMeteredNetworkAtTheStartChecksNothing() {
        val c = photo(1)
        session.metered = true
        assertEquals(CheckEnd.DESTINATION_GONE, checker().check(listOf(c), CheckControl()).end)
        assertTrue(session.verifies.isEmpty())
        assertTrue("not even the original is read", lib.opens.isEmpty())
    }

    @Test
    fun aLookWithoutTheHashesProvesNothing() {
        val c = photo(1)
        assertEquals(mapOf(c.record.destPath to CopyLook.NOT_CHECKED), BucketCopyReader(dest, session) { leaving }.look(mapOf(c.record.destPath to 3000L)))
    }

    // ------------------------------------------------------------------------ a delete from the cloud that waits

    private fun idOf(n: Long) = FakeBucketSession.pathOf(n).substringAfterLast('/')

    @Test
    fun aCopyWithADeleteFromTheCloudThatWaitsIsNotBackedUpAtTheCheck() {
        val going = photo(1)
        val staying = photo(2)
        // The cloud still holds and lists both: the delete of 1 is saved on this phone and not sent yet.
        leaving = setOf(idOf(1))
        checker().check(listOf(going, staying), CheckControl())
        assertEquals(FreeUpState.NO_MATCH, stateOf(1))
        assertEquals(FreeUpWhy.COPY_MISSING, whyOf(1))
        assertEquals(FreeUpState.VERIFIED, stateOf(2))
        assertEquals("the copy that is leaving is not even read", listOf(FakeBucketSession.pathOf(2)), session.verifies)
    }

    @Test
    fun withTheSavedRequestsUnreadableNoCopyIsVouchedFor() {
        val c = photo(1)
        leaving = null
        checker().check(listOf(c), CheckControl())
        assertTrue("not verified", stateOf(1) != FreeUpState.VERIFIED)
        assertTrue(session.verifies.isEmpty())
        val print = mapOf(c.record.destPath to com.markfoundry.gallery.actions.Fingerprint.of(FakeLibrary.bytesOf(1).inputStream()))
        val reader = BucketCopyReader(dest, session) { leaving }
        for (look in listOf(reader.lookHashed(print), reader.lookQuick(print, emptyMap()), reader.lookHashedAfter(print))) {
            assertEquals(mapOf(c.record.destPath to CopyLook.NOT_CHECKED), look)
        }
    }

    @Test
    fun everyLookAsksTheSavedRequestsAgainAndCallsALeavingCopyMissing() {
        val a = photo(1)
        val b = photo(2)
        val prints = listOf(a, b).associate { it.record.destPath to com.markfoundry.gallery.actions.Fingerprint.of(FakeLibrary.bytesOf(it.item.id).inputStream()) }
        val tags = prints.keys.associateWith { "%032x".format(7) }
        for (p in prints.keys) session.etags[p] = tags.getValue(p)
        val reader = BucketCopyReader(dest, session) { leaving }
        val there = prints.keys.associateWith { CopyLook.THERE }
        assertEquals(there, reader.lookHashed(prints, tags))
        assertEquals(there, reader.lookQuick(prints, tags))
        assertEquals(there, reader.lookHashedAfter(prints, tags))
        // The same reader, a delete saved since: asked again, not remembered from when it was made.
        leaving = setOf(idOf(1))
        val now = mapOf(a.record.destPath to CopyLook.MISSING, b.record.destPath to CopyLook.THERE)
        assertEquals("the look before a move", now, reader.lookHashed(prints, tags))
        assertEquals("the Quick check's look", now, reader.lookQuick(prints, tags))
        assertEquals("the look after a move", now, reader.lookHashedAfter(prints, tags))
    }
}
