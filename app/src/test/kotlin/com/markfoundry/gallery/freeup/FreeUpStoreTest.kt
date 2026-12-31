package com.markfoundry.gallery.freeup

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The free-up store (design 3.1): written before each step, read back whole after a kill at any byte. */
class FreeUpStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val dest = FakeCopies.DEST

    private fun rec(id: Long, state: FreeUpState = FreeUpState.CHECKING, sha: String = "") = FreeUpRecord(
        dest.target, dest.stamp, id, "DCIM/Camera/IMG_$id.jpg", "IMG_$id.jpg", "DCIM/Camera/", "image/jpeg", false, false, 3000 + id,
        1_700_000_000_000L, 11, sha, "2025/11/IMG_$id.jpg", id % 2 == 0L, 1_600_000_000_000L, if (id > 100) "g" else "", state,
        why = if (state == FreeUpState.NO_MATCH) FreeUpWhy.COPY_DIFFERENT else null, verifiedAt = if (state == FreeUpState.VERIFIED) 5 else 0,
        readLevel = ReadLevel.WHOLE,
    )

    @Test
    fun everyFieldComesBackAfterARestartAndAfterCompaction() {
        val store = storeIn(tmp.root)
        val a = rec(1, FreeUpState.VERIFIED, "ab").copy(batch = "m1/0", sentAt = 3, trashedAt = 4, expiresSec = 9, freedAt = 7, volume = "external_primary", groupSize = 2, destName = "Stick", firstSentAt = 2, lookedAfter = true, copyTag = "t-" + "9".repeat(8), readLevel = ReadLevel.SPOT)
        val b = rec(102, FreeUpState.NO_MATCH)
        store.put(listOf(a, b))
        assertEquals(listOf(a, b), storeIn(tmp.root).all())
        assertTrue(store.compact())
        assertTrue(!File(store.dir, FreeUpStore.JOURNAL).exists())
        assertEquals(listOf(a, b), storeIn(tmp.root).all())
        store.remove(listOf(a.storeKey))
        assertEquals(listOf(b), storeIn(tmp.root).all())
        assertNull(storeIn(tmp.root).get(dest.target, 1))
    }

    @Test
    fun aJournalCutAtAnyByteReadsAsTheLinesBeforeItAndTakesTheNextLine() {
        val store = storeIn(tmp.root)
        val steps = listOf(
            listOf(rec(1), rec(2)),
            listOf(rec(1, FreeUpState.VERIFIED, "aa")),
            listOf(rec(2, FreeUpState.NO_MATCH)),
            listOf(rec(1, FreeUpState.MOVING, "aa")),
            listOf(rec(1, FreeUpState.IN_TRASH, "aa")),
        )
        // What the store holds after each line, in order: a cut inside line n leaves what the n lines before it said.
        val after = ArrayList<Map<String, FreeUpRecord>>()
        val now = LinkedHashMap<String, FreeUpRecord>()
        for (s in steps) {
            store.put(s)
            for (r in s) {
                now[r.storeKey] = r
                after += LinkedHashMap(now)
            }
        }
        val journal = File(store.dir, FreeUpStore.JOURNAL)
        val full = journal.readBytes()
        val ends = full.indices.filter { full[it] == '\n'.code.toByte() }.map { it + 1 }
        for (cut in 0..full.size) {
            journal.writeBytes(full.copyOf(cut))
            // A line whose text is whole but whose line break is not there yet was written: its step may come after it, never before.
            val whole = ends.count { it <= cut } + if (ends.any { it - 1 == cut }) 1 else 0
            val expected = if (whole == 0) emptyMap() else after[whole - 1]
            val loaded = storeIn(tmp.root)
            assertEquals("cut at $cut", expected, loaded.all().associateBy { it.storeKey })
            // The next write after a kill starts on a line of its own and is read.
            loaded.put(rec(9, FreeUpState.VERIFIED, "ff"))
            assertEquals("write after cut at $cut", rec(9, FreeUpState.VERIFIED, "ff"), storeIn(tmp.root).get(dest.target, 9))
        }
    }

    @Test
    fun aKillBetweenTheSnapshotAndTheJournalChangesNothing() {
        val store = storeIn(tmp.root)
        store.put(listOf(rec(1), rec(2)))
        store.put(rec(1, FreeUpState.VERIFIED, "aa"))
        val journal = File(store.dir, FreeUpStore.JOURNAL)
        val kept = journal.readBytes()
        assertTrue(store.compact())
        journal.writeBytes(kept) // the delete never happened
        assertEquals(listOf(rec(1, FreeUpState.VERIFIED, "aa"), rec(2)), storeIn(tmp.root).all())
    }

    @Test
    fun aWriteThatFailsChangesNothingAndSaysSo() {
        val store = storeIn(tmp.root)
        store.put(rec(1))
        val dir = store.dir
        dir.deleteRecursively()
        dir.writeText("a file where the folder was")
        try {
            store.put(rec(1, FreeUpState.VERIFIED, "aa"))
            fail("a failed write must throw")
        } catch (e: FreeUpStoreFull) {
            // expected
        }
        assertEquals(FreeUpState.CHECKING, store.get(dest.target, 1)?.state)
        try {
            store.remove(listOf(rec(1).storeKey))
            fail("a failed removal must throw")
        } catch (e: FreeUpStoreFull) {
            // expected
        }
        assertEquals(1, store.all().size)
    }

    @Test
    fun aRecordThisVersionCannotReadIsLeftOutNotGuessed() {
        val store = storeIn(tmp.root)
        store.put(rec(1))
        File(store.dir, FreeUpStore.JOURNAL).appendText("""{"v":1,"op":"put","r":{"target":"saf:x","id":5,"state":"SOMETHING_NEW"}}""" + "\n")
        val newState = FreeUpStore.encode(rec(6, FreeUpState.VERIFIED, "aa")).put("state", "SOMETHING_NEW")
        val newWhy = FreeUpStore.encode(rec(7, FreeUpState.NO_MATCH)).put("why", "SOMETHING_ELSE")
        for (r in listOf(newState, newWhy)) File(store.dir, FreeUpStore.JOURNAL).appendText(JSONObject().put("v", 1).put("op", "put").put("r", r).toString() + "\n")
        assertEquals(listOf(1L), storeIn(tmp.root).all().map { it.mediaId })
    }

    @Test
    fun recordsAreFiledByDestinationAndId() {
        val store = storeIn(tmp.root)
        val other = rec(1).copy(target = "saf:other")
        store.put(listOf(rec(1), other))
        assertEquals(2, store.all().size)
        assertEquals(listOf(rec(1)), store.of(dest.target))
        assertEquals(other, store.get("saf:other", 1))
    }

    @Test
    fun aPhoneThatNeverUsedItGetsNoFiles() {
        val store = storeIn(tmp.root)
        assertTrue(store.all().isEmpty())
        store.put(emptyList())
        store.remove(emptyList())
        assertTrue(store.compact())
        assertTrue(!store.dir.exists())
    }

    @Test
    fun aRecordFromBeforeTheVolumeAndGroupSizeWereKeptHasNeither() {
        val store = storeIn(tmp.root)
        val old = FreeUpStore.encode(rec(3, FreeUpState.IN_TRASH).copy(destName = "Stick")).apply { remove("volume"); remove("groupSize"); remove("destName") }
        store.dir.mkdirs()
        File(store.dir, FreeUpStore.JOURNAL).writeText(JSONObject().put("v", 1).put("op", "put").put("r", old).toString() + "\n")
        val back = storeIn(tmp.root).get(dest.target, 3)!!
        assertEquals("", back.volume)
        assertEquals(0, back.groupSize)
        assertEquals("", back.destName) // from before the drive's name was kept: kept, with no name
    }

    @Test
    fun aRecordFromBeforeTheLookAfterAMoveWasKeptHasHadNoneAndADrivesCountsAsNothingToLookAt() {
        val store = storeIn(tmp.root)
        // A drive's record in Trash from Release 15, and a bucket's of the same shape.
        val drive = FreeUpStore.encode(rec(3, FreeUpState.IN_TRASH)).apply { remove("lookedAfter") }
        val bucket = FreeUpStore.encode(rec(4, FreeUpState.IN_TRASH).copy(target = FakeBucketSession.DEST.target, batch = "m1/0")).apply { remove("lookedAfter") }
        store.dir.mkdirs()
        File(store.dir, FreeUpStore.JOURNAL).writeText(listOf(drive, bucket).joinToString("") { JSONObject().put("v", 1).put("op", "put").put("r", it).toString() + "\n" })
        val all = storeIn(tmp.root).all()
        assertEquals(2, all.size)
        assertTrue(all.none { it.lookedAfter })
        // Only the bucket's is one to look at: the drive's has no look after its move, and its page still says how to delete.
        assertEquals(listOf(4L), AfterMoveLook.pending(all).map { it.mediaId })
        assertEquals(0, FreeUpCounts.summary(all.filter { it.mediaId == 3L }, dest, FakeClock.NOW, inFull = false).notLookedAfter)
        // The bucket's is said whatever the backup goes to now.
        assertEquals(1, FreeUpCounts.summary(all, dest, FakeClock.NOW, inFull = false).notLookedAfter)
        assertEquals(1, FreeUpCounts.summary(all, null, FakeClock.NOW, inFull = false).notLookedAfter)
    }

    @Test
    fun aRecordFromBeforeCopyTagsWereKeptHasNoneSoItsCopyIsLookedAtByLengthAndHash() {
        val store = storeIn(tmp.root)
        val old = FreeUpStore.encode(rec(5, FreeUpState.VERIFIED, "ab").copy(target = FakeBucketSession.DEST.target)).apply { remove("copyTag"); remove("readLevel") }
        store.dir.mkdirs()
        File(store.dir, FreeUpStore.JOURNAL).writeText(JSONObject().put("v", 1).put("op", "put").put("r", old).toString() + "\n")
        val back = storeIn(tmp.root).all().single()
        assertEquals("", back.copyTag)
        assertEquals(emptyMap<String, String>(), FreeUpRules.copyTags(listOf(back)))
        // Nor how far its copy was read: not a check, whatever the switch, so it is checked again.
        assertEquals(ReadLevel.NONE, back.readLevel)
        val fresh = back.copy(verifiedAt = FakeClock.NOW - 1_000)
        assertFalse(FreeUpRules.isValid(fresh, FakeBucketSession.DEST.copy(stamp = fresh.stamp), FakeClock.NOW, inFull = false))
        assertTrue(FreeUpRules.isValid(fresh.copy(readLevel = ReadLevel.SPOT), FakeBucketSession.DEST.copy(stamp = fresh.stamp), FakeClock.NOW, inFull = false))
        assertFalse(FreeUpRules.isValid(fresh.copy(readLevel = ReadLevel.SPOT), FakeBucketSession.DEST.copy(stamp = fresh.stamp), FakeClock.NOW, inFull = true))
        // A level this version does not know reads as none, and the record is still read.
        val newer = FreeUpStore.encode(back.copy(mediaId = 6)).put("readLevel", "PARTS")
        assertEquals(ReadLevel.NONE, FreeUpStore.decode(newer)!!.readLevel)
    }

    @Test
    fun aSnapshotThatCannotBeReadIsKeptAsideAndNeverCompactedOver() {
        val store = storeIn(tmp.root)
        store.put(rec(1))
        assertTrue(store.compact())
        val snapshot = File(store.dir, FreeUpStore.SNAPSHOT)
        snapshot.writeText("{\"items\": [")
        val damaged = storeIn(tmp.root)
        damaged.put(rec(2))
        assertTrue(damaged.damaged)
        assertFalse(damaged.compact())
        // What could not be read stays where it was put, and every change since stays in the journal.
        assertEquals("{\"items\": [", File(store.dir, FreeUpStore.SNAPSHOT + ".bak").readText())
        assertTrue(File(store.dir, FreeUpStore.JOURNAL).exists())
        assertEquals(listOf(2L), storeIn(tmp.root).all().map { it.mediaId })
    }

    @Test
    fun aRecordANewerVersionWroteIsNeverCompactedAway() {
        val store = storeIn(tmp.root)
        store.put(rec(1))
        assertTrue(store.compact())
        val newer = FreeUpStore.encode(rec(6, FreeUpState.VERIFIED, "aa")).put("state", "SOMETHING_NEW")
        File(store.dir, FreeUpStore.JOURNAL).appendText(JSONObject().put("v", 1).put("op", "put").put("r", newer).toString() + "\n")
        val later = storeIn(tmp.root)
        later.put(rec(2))
        assertTrue(later.damaged)
        assertFalse(later.compact())
        assertTrue(File(store.dir, FreeUpStore.JOURNAL).readText().contains("SOMETHING_NEW"))
    }

    @Test
    fun aHealthyStoreCompactsEveryTimeAndADamagedCopyPutAsideEarlierStopsNothing() {
        val store = storeIn(tmp.root)
        store.put(rec(1))
        assertTrue(store.compact())
        store.put(rec(2))
        assertTrue(store.compact())
        assertFalse(store.damaged)
        // A run that found the snapshot damaged put it aside; the next run starts from its journal and compacts again.
        File(store.dir, FreeUpStore.SNAPSHOT).writeText("not json")
        storeIn(tmp.root).put(rec(3))
        val next = storeIn(tmp.root)
        next.put(rec(4))
        assertFalse(next.damaged)
        assertTrue(next.compact())
        assertEquals("not json", File(store.dir, FreeUpStore.SNAPSHOT + ".bak").readText())
        assertEquals(listOf(3L, 4L), storeIn(tmp.root).all().map { it.mediaId })
    }

    @Test
    fun theChoicesOfTheLastCheckComeBackAndAnythingUnknownIsNoChoiceAtAll() {
        val store = storeIn(tmp.root)
        assertNull(store.options())
        val chosen = FreeUpOptions(ageDays = 90, kinds = FreeUpKinds.VIDEOS, folders = setOf("DCIM/Camera/"), includeFavourites = true, includePrivate = true)
        assertTrue(store.saveOptions(chosen))
        assertEquals(chosen, storeIn(tmp.root).options())
        val everyFolder = FreeUpOptions(ageDays = 365)
        assertTrue(store.saveOptions(everyFolder))
        assertEquals(everyFolder, storeIn(tmp.root).options())
        // Never the defaults, which could offer more than the check chose (every folder, a younger age).
        for (text in listOf("""{"age": 90, "kinds": "SOMETHING_NEW", "favourites": false, "private": false}""", """{"kinds": "PHOTOS", "favourites": false, "private": false}""", "[")) {
            File(store.dir, FreeUpStore.OPTIONS).writeText(text)
            assertNull(text, storeIn(tmp.root).options())
        }
    }

    @Test
    fun checkVideosInFullComesBackAndChoicesSavedBeforeItAreOff() {
        val store = storeIn(tmp.root)
        val inFull = FreeUpOptions(checkVideosInFull = true)
        assertTrue(store.saveOptions(inFull))
        assertEquals(inFull, storeIn(tmp.root).options())
        // Written before the switch was there: off, as the check was then.
        File(store.dir, FreeUpStore.OPTIONS).writeText("""{"age": 90, "kinds": "PHOTOS", "favourites": false, "private": false}""")
        assertEquals(FreeUpOptions(ageDays = 90, kinds = FreeUpKinds.PHOTOS), storeIn(tmp.root).options())
        // And the worker is given it.
        assertTrue(FreeUpScheduler.optionsOf(FreeUpScheduler.dataOf(inFull)).checkVideosInFull)
        assertFalse(FreeUpScheduler.optionsOf(FreeUpScheduler.dataOf(FreeUpOptions())).checkVideosInFull)
    }

    @Test
    fun aFailedSaveLeavesNoEarlierChoicesBehind() {
        val store = storeIn(tmp.root)
        val withFavourites = FreeUpOptions(includeFavourites = true)
        assertTrue(store.saveOptions(withFavourites))
        // The new choices cannot be written (the disk is full): the earlier ones are never believed, in this run or after a restart.
        File(store.dir, FreeUpStore.OPTIONS + ".tmp").mkdirs()
        assertFalse(store.saveOptions(FreeUpOptions()))
        assertNull(store.options())
        assertTrue(File(store.dir, FreeUpStore.OPTIONS).exists()) // the old file is still there...
        assertNull(storeIn(tmp.root).options()) // ...and the marker keeps it from driving a move after a restart
        File(store.dir, FreeUpStore.OPTIONS + ".tmp").delete()
        // A kill in the middle of a save leaves the marker: nothing is believed until a save finishes.
        assertTrue(store.saveOptions(withFavourites))
        File(store.dir, FreeUpStore.OPTIONS_SAVING).createNewFile()
        assertNull(storeIn(tmp.root).options())
        assertTrue(store.saveOptions(withFavourites))
        assertFalse(File(store.dir, FreeUpStore.OPTIONS_SAVING).exists())
        assertEquals(withFavourites, storeIn(tmp.root).options())
        // A folder that cannot be written: in this run its choices are not believed.
        assertTrue(store.saveOptions(withFavourites))
        store.dir.setWritable(false)
        try {
            assertFalse(store.saveOptions(FreeUpOptions()))
            assertNull(store.options())
        } finally {
            store.dir.setWritable(true)
        }
        assertTrue(store.saveOptions(FreeUpOptions()))
        assertEquals(FreeUpOptions(), store.options())
    }

    @Test
    fun aDriveSeenUnpluggedIsRememberedByItsVolumeAndBootAtMostOnceAMinute() {
        val store = storeIn(tmp.root)
        assertNull(store.awayAt("1234-ABCD"))
        store.markAway("1234-ABCD", 1_000_000, boot = 7)
        assertEquals(AwayNote(1_000_000, 7), storeIn(tmp.root).awayAt("1234-abcd"))
        store.markAway("1234-ABCD", 1_030_000, boot = 7)
        assertEquals(AwayNote(1_000_000, 7), store.awayAt("1234-ABCD"))
        store.markAway("1234-ABCD", 1_030_000, boot = 8) // another start of the phone: noted at once
        assertEquals(AwayNote(1_030_000, 8), store.awayAt("1234-ABCD"))
        store.markAway("1234-ABCD", 1_100_000, boot = 8)
        assertEquals(AwayNote(1_100_000, 8), store.awayAt("1234-ABCD"))
        assertNull(store.awayAt("5678-EF01"))
        // A note of round 2 (a bare time, no boot) says nothing.
        File(store.dir, FreeUpStore.AWAY).writeText("""{"1234-abcd": 5000}""")
        assertNull(storeIn(tmp.root).awayAt("1234-ABCD"))
    }

    @Test
    fun theChoicesKeptAreTheOnesACheckWasAskedWithSoItMayStart() {
        val asked = FreeUpOptions(ageDays = 90, folders = setOf("DCIM/Camera/", "Pictures/Trips/"), includeFavourites = true)
        assertTrue(storeIn(tmp.root).saveOptions(asked))
        assertNull(FreeUpRules.choicesEnd(storeIn(tmp.root).options(), asked)) // after a restart too
        File(storeIn(tmp.root).dir, FreeUpStore.OPTIONS_SAVING).createNewFile() // a save that did not finish
        assertEquals(CheckEnd.NO_ROOM, FreeUpRules.choicesEnd(storeIn(tmp.root).options(), asked))
    }
}
