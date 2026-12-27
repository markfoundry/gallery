package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of what is offered (design 2.1, 1.7, 8.1), each one against the behaviour it replaces. */
class FreeUpRulesTest {
    private val clock = FakeClock()
    private val lib = FakeLibrary(clock)
    private val config = BackupConfig(treeUri = FakeCopies.TREE, destName = "Stick")
    private val dest = FakeCopies.DEST
    private val day = FakeClock.DAY

    /** The phone restarted a day ago: every copy of the ledger (written 100 days ago) was written before it. */
    private val settled = FakeClock.NOW - day

    private fun ledgerOf(vararg items: MediaItem): Map<String, BackupRecord> = items.associate { backedUp(it).second.let { r -> r.key to r } }

    private fun offer(
        items: List<MediaItem> = lib.items(),
        ledger: Map<String, BackupRecord> = ledgerOf(*items.toTypedArray()),
        facts: FreeUpFacts = FreeUpFacts(copiesSettledBeforeMs = settled, volumes = items.associate { it.id to "external_primary" }),
        options: FreeUpOptions = FreeUpOptions(),
        records: Map<Long, FreeUpRecord> = emptyMap(),
    ) = FreeUpRules.offer(items, config, dest, ledger, records, facts, options, clock.t)

    @Test
    fun anOldBackedUpPhotoIsOfferedAndNothingElseIsCounted() {
        lib.add(1)
        val o = offer()
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertTrue(o.kept.isEmpty())
        assertEquals(1, o.backedUp)
    }

    @Test
    fun takenAndAddedMustBothBeOlderThanTheAge() {
        lib.add(1, takenMs = clock.t - 400 * day, addedSec = (clock.t - 2 * day) / 1000) // an old photo received two days ago
        lib.add(2, takenMs = clock.t - 5 * day, addedSec = (clock.t - 300 * day) / 1000)
        lib.add(3, takenMs = 0, modifiedSec = 0, addedSec = 0) // no date at all
        lib.add(4)
        val o = offer()
        assertEquals(listOf(4L), o.candidates.map { it.item.id })
        assertEquals(3, o.kept[KeptReason.RECENT])
    }

    @Test
    fun theAgeIsNeverUnderSevenDays() {
        lib.add(1, takenMs = clock.t - 3 * day, addedSec = (clock.t - 3 * day) / 1000, modifiedSec = (clock.t - 3 * day) / 1000)
        lib.add(2, takenMs = clock.t - 8 * day, addedSec = (clock.t - 8 * day) / 1000, modifiedSec = (clock.t - 8 * day) / 1000)
        val o = offer(options = FreeUpOptions(ageDays = 1))
        assertEquals(listOf(2L), o.candidates.map { it.item.id })
        assertEquals(7, FreeUpOptions(ageDays = 0).effectiveAgeDays)
    }

    @Test
    fun aPhotoChangedInTheLastDayStays() {
        lib.add(1, modifiedSec = (clock.t - 3_600_000) / 1000)
        lib.add(2)
        assertEquals(listOf(2L), offer().candidates.map { it.item.id })
        assertEquals(1, offer().kept[KeptReason.CHANGED_TODAY])
    }

    @Test
    fun onlyAPhotoTheLedgerHasAsItIsNowIsOffered() {
        val a = lib.add(1)
        val b = lib.add(2)
        val edited = backedUp(b).second.copy(sizeBytes = b.sizeBytes + 1)
        val o = offer(ledger = mapOf(backedUp(a).second.let { it.key to it }, edited.key to edited))
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertEquals(1, o.kept[KeptReason.NOT_BACKED_UP_AS_NOW])
        assertEquals(1, o.backedUp)
    }

    @Test
    fun aFavouriteStaysUnlessIncluded() {
        lib.add(1, favorite = true)
        assertTrue(offer().candidates.isEmpty())
        assertEquals(1, offer().kept[KeptReason.FAVOURITE])
        assertEquals(listOf(1L), offer(options = FreeUpOptions(includeFavourites = true)).candidates.map { it.item.id })
    }

    @Test
    fun aPrivateFolderStaysEvenWhileRevealedUnlessIncluded() {
        lib.add(1, folder = "DCIM/Camera/")
        val facts = FreeUpFacts(copiesSettledBeforeMs = settled, privateFolders = setOf("DCIM/Camera/"), volumes = mapOf(1L to "external_primary"))
        assertEquals(1, offer(facts = facts).kept[KeptReason.PRIVATE_FOLDER])
        assertEquals(1, offer(facts = facts, options = FreeUpOptions(includePrivate = true)).candidates.size)
    }

    @Test
    fun idKeyedDataAlwaysStaysAndAStoreThatCannotBeReadKeepsEverything() {
        lib.add(1)
        lib.add(2)
        val vols = mapOf(1L to "external_primary", 2L to "external_primary")
        assertEquals(listOf(2L), offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, idData = setOf(1L), volumes = vols)).candidates.map { it.item.id })
        val unknown = offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, idDataUnknown = true, volumes = vols), options = FreeUpOptions(includeFavourites = true, includePrivate = true))
        assertTrue(unknown.candidates.isEmpty())
        assertEquals(2, unknown.kept[KeptReason.ID_DATA])
    }

    @Test
    fun inUseRecoveryCopiesAndTheVaultStay() {
        lib.add(1)
        lib.add(2, name = "IMG_2_original.jpg")
        lib.add(3, name = "IMG_3_unfinished (1).jpg")
        lib.add(4)
        lib.add(5)
        val vols = (1L..5L).associateWith { "external_primary" }
        val o = offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, inUse = setOf(1L), vaultOffered = setOf(4L), volumes = vols))
        assertEquals(listOf(5L), o.candidates.map { it.item.id })
        assertEquals(1, o.kept[KeptReason.IN_USE])
        assertEquals(2, o.kept[KeptReason.RECOVERY_COPY])
        assertEquals(1, o.kept[KeptReason.VAULT])
        assertTrue(offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, inUseUnknown = true, volumes = vols)).candidates.isEmpty())
    }

    @Test
    fun aPhotoOnTheDestinationsCardOrOfAnUnknownVolumeStays() {
        lib.add(1, volume = "1234-abcd")
        lib.add(2)
        lib.add(3)
        val o = offer(facts = FreeUpFacts(copiesSettledBeforeMs = settled, volumes = mapOf(1L to "1234-abcd", 2L to "external_primary")))
        assertEquals(listOf(2L), o.candidates.map { it.item.id })
        assertEquals(2, o.kept[KeptReason.SAME_VOLUME])
    }

    @Test
    fun sameVolumeMatchesMediaStoreNamesToTreeIds() {
        assertTrue(FreeUpRules.sameVolume("external_primary", "primary"))
        assertTrue(FreeUpRules.sameVolume("1234-abcd", "1234-ABCD"))
        assertFalse(FreeUpRules.sameVolume("external_primary", "1234-ABCD"))
        assertFalse(FreeUpRules.sameVolume("5678-ef01", "1234-ABCD"))
        assertTrue(FreeUpRules.sameVolume("", "1234-ABCD"))
        assertTrue(FreeUpRules.sameVolume(null, "1234-ABCD"))
    }

    @Test
    fun aPairIsAllOrNoneAndHalfEligibleKeepsBoth() {
        lib.add(1, name = "PXL_1.jpg")
        lib.add(2, name = "PXL_1.mp4", video = true, favorite = true) // the clip stays (a favourite): the still stays with it
        lib.add(3, name = "RAW_3.dng")
        lib.add(4, name = "RAW_3.jpg")
        val o = offer()
        assertEquals(listOf(3L, 4L), o.candidates.map { it.item.id }.sorted())
        assertEquals(1, o.kept[KeptReason.PARTNER_KEPT])
        assertEquals(1, o.kept[KeptReason.FAVOURITE])
        assertEquals(o.candidates.first { it.item.id == 3L }.group, o.candidates.first { it.item.id == 4L }.group)
        // Photos only: the clip is not chosen, so the still stays too.
        val photos = offer(options = FreeUpOptions(kinds = FreeUpKinds.PHOTOS, includeFavourites = true))
        assertFalse(photos.candidates.any { it.item.id == 1L || it.item.id == 2L })
    }

    @Test
    fun aBurstIsOneGroupAndAPartnerNotBackedUpKeepsIt() {
        val a = lib.add(1, name = "00000IMG_00000_BURST20201010123456789_COVER.jpg")
        lib.add(2, name = "00001IMG_00001_BURST20201010123456789.jpg")
        val o = offer(ledger = ledgerOf(a))
        assertTrue(o.candidates.isEmpty())
        assertEquals(1, o.kept[KeptReason.PARTNER_KEPT])
    }

    @Test
    fun foldersAndKindsNotChosenAreCountedApart() {
        lib.add(1, folder = "DCIM/Camera/")
        lib.add(2, folder = "DCIM/Camera/", video = true, name = "VID_2.mp4")
        val c = BackupConfig(treeUri = FakeCopies.TREE, albums = setOf("DCIM/Camera/", "Pictures/Trips/"))
        lib.add(3, folder = "Pictures/Trips/")
        val items = lib.items()
        val o = FreeUpRules.offer(items, c, dest, ledgerOf(*items.toTypedArray()), emptyMap(), FreeUpFacts(copiesSettledBeforeMs = settled, volumes = items.associate { it.id to "external_primary" }),
            FreeUpOptions(kinds = FreeUpKinds.PHOTOS, folders = setOf("dcim/camera")), clock.t)
        assertEquals(listOf(1L), o.candidates.map { it.item.id })
        assertEquals(2, o.kept[KeptReason.NOT_CHOSEN])
    }

    @Test
    fun anItemInAStepOfItsOwnIsNotOfferedAgain() {
        val a = lib.add(1)
        val moving = FreeUpRecord(dest.target, dest.stamp, 1, "k", a.name, a.relativePath, a.mime, false, false, a.sizeBytes, a.modifiedSec * 1000, 0, "x", "d", false, 0, "", FreeUpState.MOVING)
        assertEquals(1, offer(records = mapOf(1L to moving)).kept[KeptReason.IN_PROGRESS])
        assertEquals(1, offer(records = mapOf(1L to moving.copy(state = FreeUpState.NO_MATCH))).candidates.size)
    }

    @Test
    fun aDestinationOnThisPhoneOrOfAnotherProviderIsRefused() {
        assertEquals(FreeUpRefusal.NO_DESTINATION, FreeUpRules.destinationOf(BackupConfig()).second)
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, FreeUpRules.destinationOf(BackupConfig(treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups")).second)
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, FreeUpRules.destinationOf(BackupConfig(treeUri = "content://com.example.provider/tree/root")).second)
        val (d, why) = FreeUpRules.destinationOf(config)
        assertNull(why)
        assertEquals("saf:${FakeCopies.TREE}", d!!.target)
        assertEquals("vol:1234-abcd", d.stamp)
        assertEquals("1234-ABCD", d.volumeId)
    }

    /** Every tree shape the system picker gives (measured on the emulator, docs/FREE_UP_SPACE.md section 10), and some it may. */
    @Test
    fun everyTreeShapeIsToldApart() {
        fun why(tree: String) = FreeUpRules.destinationOf(BackupConfig(treeUri = tree)).second
        val storage = "content://com.android.externalstorage.documents/tree/"
        // The phone's own storage, at its top, nested, and through the provider's Documents root ("home").
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "primary%3ADocuments%2FPhotoBackup"))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "home%3APhotoBackup"))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "home%3A"))
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, why(storage + "HOME%3AA%2FB"))
        // Another provider: Downloads (its ids are "raw:" paths or "msf:" numbers), a cloud app, anything else.
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why("content://com.android.providers.downloads.documents/tree/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2FPhotoBackup"))
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why("content://com.android.providers.downloads.documents/tree/msf%3A1234"))
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why("content://com.example.cloud.documents/tree/root"))
        // Not a tree at all, or a tree with no root id.
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why(storage.removeSuffix("tree/") + "document/1234-ABCD%3AX"))
        assertEquals(FreeUpRefusal.UNKNOWN_STORAGE, why(storage + "%3AX"))
        // A card or a USB drive, at its top or nested: a destination, whose volume is asked about at run time.
        for (tree in listOf(storage + "37ED-1911%3AFreeUpProbe", storage + "37ED-1911%3AFreeUpProbe%2Finner")) {
            val (d, refusal) = FreeUpRules.destinationOf(BackupConfig(treeUri = tree))
            assertNull(refusal)
            assertEquals("37ED-1911", d!!.volumeId)
        }
    }

    @Test
    fun onlyAMountedVolumeThatIsNotThePhonesOwnLetsItGoOn() {
        val phone = StorageVolumeInfo(uuid = null, primary = true, mounted = true)
        val card = StorageVolumeInfo(uuid = "1234-abcd", primary = false, mounted = true)
        assertNull(FreeUpRules.volumeRefusal(dest, listOf(phone, card)))
        // Unplugged, listed but not mounted, or a volume of another id: not connected.
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, listOf(phone)))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, listOf(phone, card.copy(mounted = false))))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, listOf(phone, card.copy(uuid = "1234-ABCE"))))
        assertEquals(FreeUpRefusal.NOT_CONNECTED, FreeUpRules.volumeRefusal(dest, emptyList()))
        // That id on the phone's own storage (adopted storage): on this phone.
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, FreeUpRules.volumeRefusal(dest, listOf(card.copy(primary = true))))
        // A destination whose root is the phone's own, however it got here.
        assertEquals(FreeUpRefusal.ON_THIS_PHONE, FreeUpRules.volumeRefusal(dest.copy(volumeId = "home"), listOf(phone, card)))
    }

    @Test
    fun aCheckIsValidADayAtTheDestinationAndStampItWasMadeAt() {
        val r = FreeUpRecord(dest.target, dest.stamp, 1, "k", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d", false, 0, "", FreeUpState.VERIFIED, verifiedAt = clock.t - 1000)
        assertTrue(FreeUpRules.isValid(r, dest, clock.t))
        assertFalse(FreeUpRules.isValid(r.copy(verifiedAt = clock.t - FreeUpLimits.VALID_MS), dest, clock.t))
        assertFalse(FreeUpRules.isValid(r.copy(verifiedAt = clock.t + 1000), dest, clock.t)) // a clock that went back
        assertFalse(FreeUpRules.isValid(r.copy(stamp = "vol:other"), dest, clock.t))
        assertFalse(FreeUpRules.isValid(r.copy(target = "saf:other"), dest, clock.t))
        assertFalse(FreeUpRules.isValid(r.copy(sha256 = ""), dest, clock.t))
        assertFalse(FreeUpRules.isValid(r.copy(state = FreeUpState.NO_MATCH), dest, clock.t))
    }

    @Test
    fun batchesAreNeverOverTwoHundredAndKeepGroupsWhole() {
        fun rec(id: Long, group: String = "", of: Int = 1) = FreeUpRecord(dest.target, dest.stamp, id, "k$id", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d", false, id, group, FreeUpState.VERIFIED, verifiedAt = clock.t - 1, groupSize = of)
        val records = (1L..450L).map { if (it in 199L..202L) rec(it, "g", 4) else rec(it) }
        val batches = FreeUpRules.batches(records, dest, clock.t)
        assertTrue(batches.all { it.size <= 200 })
        assertEquals(200, FreeUpLimits.BATCH_SIZE)
        assertEquals(450, batches.sumOf { it.size })
        assertEquals(1, batches.count { b -> b.any { it.group == "g" } })
        // A group with one member that is not valid does not go at all; a group too big for one request neither.
        val broken = FreeUpRules.batches(listOf(rec(1, "p", 2), rec(2, "p", 2).copy(state = FreeUpState.NO_MATCH)), dest, clock.t)
        assertTrue(broken.isEmpty())
        val huge = FreeUpRules.batches((1L..201L).map { rec(it, "burst", 201) }, dest, clock.t)
        assertTrue(huge.isEmpty())
    }

    @Test
    fun privateFoldersThatCannotBeReadKeepEveryPhotoUnlessPrivateIsIncluded() {
        lib.add(1)
        val facts = FreeUpFacts(copiesSettledBeforeMs = settled, privateUnknown = true, volumes = mapOf(1L to "external_primary"))
        assertEquals(1, offer(facts = facts).kept[KeptReason.PRIVATE_FOLDER])
        assertEquals(listOf(1L), offer(facts = facts, options = FreeUpOptions(includePrivate = true)).candidates.map { it.item.id })
    }

    @Test
    fun aCopyWrittenInTheLastDayOrSinceThePhoneLastStartedStays() {
        val item = lib.add(1)
        val (key, row) = backedUp(item).second.let { it.key to it }
        fun keptWith(copyAtMs: Long, settledBefore: Long) =
            offer(ledger = mapOf(key to row.copy(atMs = copyAtMs)), facts = FreeUpFacts(copiesSettledBeforeMs = settledBefore, volumes = mapOf(1L to "external_primary")))
        val restarted = clock.t - day // the phone restarted a day ago, or the drive was last seen unplugged then
        assertEquals(1, keptWith(clock.t - 2 * 3_600_000, restarted).kept[KeptReason.COPY_JUST_WRITTEN]) // two hours old
        assertEquals(1, keptWith(clock.t - FreeUpLimits.COPY_SETTLE_MS + 1, clock.t).kept[KeptReason.COPY_JUST_WRITTEN])
        assertEquals(1, keptWith(clock.t - 3 * day, clock.t - 5 * day).kept[KeptReason.COPY_JUST_WRITTEN]) // written since the last start
        assertEquals(1, keptWith(0, restarted).kept[KeptReason.COPY_JUST_WRITTEN]) // no time: not known to be old
        assertEquals(1, keptWith(clock.t - 3 * day, 0).kept[KeptReason.COPY_JUST_WRITTEN]) // the last start not known
        assertEquals(listOf(1L), keptWith(clock.t - 3 * day, restarted).candidates.map { it.item.id })
        assertEquals(FreeUpLimits.COPY_SETTLE_MS, day)
    }

    @Test
    fun ofItemsThatShareOneCopyOnlyOneIsOfferedAndNoneOnceTheCopyFreedAnother() {
        val a = lib.add(1)
        val b = lib.add(2, name = "IMG_1 copy.jpg") // identical bytes: the backup found its copy already there and kept one
        val c = lib.add(3)
        val ledger = listOf(backedUp(a, "2025/11/IMG_1.jpg").second, backedUp(b, "2025/11/img_1.JPG").second, backedUp(c, "2025/11/IMG_3.jpg").second)
            .associateBy { it.key }
        val o = offer(ledger = ledger)
        assertEquals(listOf(1L, 3L), o.candidates.map { it.item.id }.sorted())
        assertEquals(1, o.kept[KeptReason.SHARES_A_COPY])
        // The copy already freed item 9 (moved or freed before): neither of the two that share it goes.
        val freed = FreeUpRecord(dest.target, dest.stamp, 9, "k9", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "2025/11/IMG_1.jpg", false, 0, "", FreeUpState.FREED)
        val after = offer(ledger = ledger, records = mapOf(9L to freed))
        assertEquals(listOf(3L), after.candidates.map { it.item.id })
        assertEquals(2, after.kept[KeptReason.SHARES_A_COPY])
    }

    @Test
    fun aCandidateKnowsItsGroupsSizeAndABatchNeedsTheWholeGroupCheckedAndOffered() {
        lib.add(3, name = "RAW_3.dng")
        lib.add(4, name = "RAW_3.jpg")
        lib.add(5)
        val o = offer()
        assertEquals(mapOf(3L to 2, 4L to 2, 5L to 1), o.candidates.associate { it.item.id to it.groupSize })
        fun rec(id: Long, group: String = "", of: Int = 1) = FreeUpRecord(dest.target, dest.stamp, id, "k$id", "n", "f", "image/jpeg", false, false, 10, 0, 0, "sha", "d$id", false, id, group, FreeUpState.VERIFIED, verifiedAt = clock.t - 1, groupSize = of)
        val pair = listOf(rec(3, "g", 2), rec(4, "g", 2))
        assertEquals(listOf(listOf(3L, 4L)), FreeUpRules.batches(pair, dest, clock.t).map { b -> b.map { it.mediaId } })
        // A check that stopped between the two: one record of a group of two never moves.
        assertTrue(FreeUpRules.batches(listOf(rec(3, "g", 2)), dest, clock.t).isEmpty())
        // A record from before the size was kept never moves as part of a group.
        assertTrue(FreeUpRules.batches(listOf(rec(3, "g", 0), rec(4, "g", 0)), dest, clock.t).isEmpty())
        // Offered now: only those, and a group only at the size it has now.
        val offered = mapOf(3L to 2, 4L to 2, 5L to 1)
        assertEquals(listOf(3L, 4L, 5L), FreeUpRules.batches(pair + rec(5), dest, clock.t, offered = offered).flatten().map { it.mediaId })
        assertEquals(listOf(3L, 4L), FreeUpRules.batches(pair + rec(5), dest, clock.t, offered = offered - 5L).flatten().map { it.mediaId })
        assertTrue(FreeUpRules.batches(pair, dest, clock.t, offered = mapOf(3L to 3, 4L to 3)).isEmpty())
        assertTrue(FreeUpRules.batches(pair, dest, clock.t, offered = mapOf(3L to 2)).isEmpty())
    }

    @Test
    fun aStoreIsReadWholeOnlyWhenItsLoaderSaysSoAndNoDamagedCopyIsNewerThanIt() {
        val dir = java.nio.file.Files.createTempDirectory("facts").toFile()
        try {
            val file = java.io.File(dir, "albums.json")
            val bak = java.io.File(dir, "albums.json.bak")
            assertTrue(FreeUpFactsReader.readWhole(true, file)) // never written: nothing to know
            assertFalse(FreeUpFactsReader.readWhole(false, file))
            bak.writeText("damaged")
            bak.setLastModified(2_000_000)
            assertFalse(FreeUpFactsReader.readWhole(true, file)) // put aside, nothing written since: what it held is not known
            file.writeText("{}")
            file.setLastModified(1_000_000)
            assertFalse(FreeUpFactsReader.readWhole(true, file))
            file.setLastModified(3_000_000)
            assertTrue(FreeUpFactsReader.readWhole(true, file)) // written again since: the user's own new state
        } finally {
            dir.deleteRecursively()
        }
    }
}
