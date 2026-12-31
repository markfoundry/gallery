package com.markfoundry.gallery.freeup

import com.markfoundry.sealedbucket.backup.SimulatedKill
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The check (design 1.4): only equal bytes, read in full on both sides with the photo unchanged in between, verify an item. */
class FreeUpCheckerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val copies = FakeCopies()
    private val dest = FakeCopies.DEST
    private val store by lazy { storeIn(tmp.root) }
    private val running = FreeUpRunning()

    private fun checker(c: CopyReader = copies) = FreeUpChecker(store, lib, c, running, clock::now, inFull = false)

    /** A photo with its copy on the drive, byte for byte. */
    private fun photo(id: Long, bytes: ByteArray = FakeLibrary.bytesOf(id)): FreeUpCandidate {
        val item = lib.add(id, bytes)
        val c = candidate(item)
        copies.files[c.record.destPath] = bytes.copyOf()
        return c
    }

    private fun stateOf(id: Long) = store.get(dest.target, id)?.state
    private fun whyOf(id: Long) = store.get(dest.target, id)?.why

    @Test
    fun anEqualCopyVerifiesTheItemBoundToTheDestinationAndTheTime() {
        val c = photo(1)
        val r = checker().check(listOf(c), CheckControl())
        assertEquals(CheckEnd.DONE, r.end)
        assertEquals(1, r.verified)
        val rec = store.get(dest.target, 1)!!
        assertEquals(FreeUpState.VERIFIED, rec.state)
        assertEquals(dest.stamp, rec.stamp)
        assertEquals("Stick", rec.destName) // the drive's name at the check, for the Freed up list after a drive change
        assertEquals(clock.t, rec.verifiedAt)
        assertEquals(64, rec.sha256.length)
        assertEquals(lib.entries.getValue(1).row.generation, rec.generation)
        assertEquals(listOf(1L to false), lib.opens)
        assertEquals(listOf(c.record.destPath), copies.reads)
        assertEquals("external_primary", rec.volume)
    }

    @Test
    fun aReadThatDoesNotSayHowFarItWentOrASpotCheckWithNoPartsIsNotACheck() {
        val c = photo(1)
        copies.level = ReadLevel.NONE
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpState.NO_MATCH to FreeUpWhy.COPY_NOT_CHECKED, stateOf(1) to whyOf(1))
        copies.level = ReadLevel.SPOT // the checksum matched, but no part was read to compare with the file
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpState.NO_MATCH to FreeUpWhy.COPY_NOT_CHECKED, stateOf(1) to whyOf(1))
        copies.level = ReadLevel.WHOLE
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpState.VERIFIED to ReadLevel.WHOLE, store.get(dest.target, 1)!!.let { it.state to it.readLevel })
    }

    @Test
    fun aRecordKeepsHowManyItsGroupHadSoAHalfCheckedGroupNeverMoves() {
        val a = photo(1).copy(group = "pair", groupSize = 2)
        val b = photo(2).copy(group = "pair", groupSize = 2)
        checker().check(listOf(a, b), CheckControl())
        assertEquals(listOf(2, 2), listOf(1L, 2L).map { store.get(dest.target, it)!!.groupSize })
    }

    @Test
    fun aCopyMadeWithoutLocationAccessDoesNotMatchTheOriginal() {
        // The backup read the redacted file: same length, the GPS bytes zeroed. The check reads the original, so they differ.
        val full = FakeLibrary.bytesOf(1)
        val c = photo(1, full)
        copies.files[c.record.destPath] = full.copyOf().also { b -> for (i in 100 until 140) b[i] = 0 }
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpState.NO_MATCH, stateOf(1))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(1))
        assertTrue(FreeUpWhy.COPY_DIFFERENT.backUpAgain)
    }

    @Test
    fun withoutLocationAccessTheCheckDoesNotStart() {
        val c = photo(1)
        lib.canReadOriginals = false
        assertEquals(CheckEnd.LOCATION_ACCESS_LOST, checker().check(listOf(c), CheckControl()).end)
        assertTrue(lib.opens.isEmpty())
        assertTrue(copies.reads.isEmpty())
        assertTrue(store.all().isEmpty())
        assertTrue("not a line is written", !File(store.dir, FreeUpStore.JOURNAL).exists())
    }

    @Test
    fun aCopyThatDiffersByOneByteIsKept() {
        val c = photo(1)
        copies.files.getValue(c.record.destPath).also { it[2999] = (it[2999] + 1).toByte() }
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(1))
    }

    @Test
    fun missingCutShortOtherSizeAFolderOrAFailedListingNeverVerify() {
        val missing = photo(1)
        copies.files.remove(missing.record.destPath)
        val cut = photo(2)
        copies.files[cut.record.destPath] = copies.files.getValue(cut.record.destPath).copyOf(1000)
        val folder = photo(3)
        copies.files.remove(folder.record.destPath)
        copies.dirs += folder.record.destPath
        checker().check(listOf(missing, cut, folder), CheckControl())
        assertEquals(FreeUpWhy.COPY_MISSING, whyOf(1))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(2))
        assertEquals(FreeUpWhy.COPY_MISSING, whyOf(3))
        val unlisted = photo(4)
        copies.listingFails = true
        checker().check(listOf(unlisted), CheckControl())
        assertEquals(FreeUpWhy.COPY_NOT_CHECKED, whyOf(4))
        assertTrue(store.all().none { it.state == FreeUpState.VERIFIED })
    }

    @Test
    fun aDriveThatGivesNoSizesIsDecidedByTheFullRead() {
        copies.noSizes = true
        val same = photo(1)
        val cut = photo(2)
        copies.files[cut.record.destPath] = copies.files.getValue(cut.record.destPath).copyOf(2999)
        checker().check(listOf(same, cut), CheckControl())
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertEquals(FreeUpWhy.COPY_DIFFERENT, whyOf(2))
    }

    @Test
    fun aDriveThatVanishesMidCheckEndsItAndTheItemItWasOnIsACandidateAgain() {
        val a = photo(1)
        val b = photo(2)
        val c = photo(3)
        copies.goneAfterReads = 1
        val r = checker().check(listOf(a, b, c), CheckControl())
        assertEquals(CheckEnd.DESTINATION_GONE, r.end)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertNull(stateOf(2))
        assertNull(stateOf(3))
    }

    @Test
    fun aPhotoEditedWhileItsCopyWasReadIsKept() {
        val c = photo(1)
        val copiesThatEdit = object : CopyReader by copies {
            override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead =
                copies.read(destPath, expectedSize, stop).also { lib.edit(1) }
        }
        checker(copiesThatEdit).check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.PHOTO_CHANGED, whyOf(1))
    }

    @Test
    fun aPhotoChangedSinceTheBackupIsNotBackedUpAsItIsNow() {
        val c = photo(1)
        lib.edit(1, sameSecond = false)
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.NOT_BACKED_UP_AS_NOW, whyOf(1))
        assertTrue(copies.reads.isEmpty())
    }

    @Test
    fun aPhotoOnTheDestinationsVolumeIsKeptAtTheRead() {
        val item = lib.add(1, volume = "1234-abcd")
        val c = candidate(item)
        copies.files[c.record.destPath] = lib.bytes(1).copyOf()
        checker().check(listOf(c), CheckControl())
        assertEquals(FreeUpWhy.SAME_VOLUME, whyOf(1))
    }

    @Test
    fun stopHoldAndPauseEndAtAnItemBoundary() {
        val a = photo(1)
        val b = photo(2)
        var stop = false
        val r = checker().check(listOf(a, b), CheckControl(stop = { stop }, progress = { if (it.done == 1) stop = true }))
        assertEquals(CheckEnd.STOPPED, r.end)
        assertEquals(FreeUpState.VERIFIED, stateOf(1))
        assertNull(stateOf(2))
        assertTrue("the next item is not even opened", lib.opens.none { it.first == 2L })
        val c = photo(3)
        assertEquals(CheckEnd.BACKUP_RUNNING, checker().check(listOf(c), CheckControl(hold = { CheckEnd.BACKUP_RUNNING })).end)
        assertNull(stateOf(3))
        assertTrue(lib.opens.none { it.first == 3L })
        val d = photo(4)
        assertEquals(CheckEnd.PAUSED, checker().check(listOf(c, d), CheckControl(between = { false })).end)
        assertEquals(1, store.all().count { it.mediaId in setOf(3L, 4L) && it.state == FreeUpState.VERIFIED })
    }

    @Test
    fun aValidCheckIsNotDoneAgainAndAnItemInAStepOfItsOwnIsNotTouched() {
        val a = photo(1)
        val b = photo(2)
        checker().check(listOf(a), CheckControl())
        store.put(store.get(dest.target, 1)!!.copy(mediaId = 2, state = FreeUpState.MOVING))
        copies.reads.clear()
        val r = checker().check(listOf(a, b), CheckControl())
        assertEquals(0, r.total)
        assertTrue(copies.reads.isEmpty())
        assertEquals(FreeUpState.MOVING, stateOf(2))
        // A day later the first is checked again.
        clock.t += FreeUpLimits.VALID_MS
        assertEquals(1, checker().check(listOf(a), CheckControl()).verified)
    }

    @Test
    fun aSecondCheckWhileOneRunsDoesNothing() {
        val a = photo(1)
        running.tryEnter()
        val r = checker().check(listOf(a), CheckControl())
        assertTrue(r.busy)
        assertTrue(store.all().isEmpty())
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun aStoreThatCannotBeWrittenEndsTheCheckBeforeAnyRead() {
        val a = photo(1)
        val dir = store.dir
        dir.parentFile.mkdirs()
        File(dir.path).writeText("not a folder")
        assertEquals(CheckEnd.NO_ROOM, checker().check(listOf(a), CheckControl()).end)
        assertTrue(lib.opens.isEmpty())
    }

    @Test
    fun aKillMidCheckLeavesCheckingWhichRecoveryMakesACandidate() {
        val a = photo(1)
        val dying = object : CopyReader by copies {
            override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead = throw SimulatedKill()
        }
        try {
            checker(dying).check(listOf(a), CheckControl())
        } catch (e: SimulatedKill) {
            // the process is gone
        }
        val after = storeIn(tmp.root)
        assertEquals(FreeUpState.CHECKING, after.get(dest.target, 1)?.state)
        FreeUpRecovery(after, lib, FreeUpRunning(), clock.t).recover(dest)
        assertNull(after.get(dest.target, 1))
    }
}
