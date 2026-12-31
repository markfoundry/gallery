package com.markfoundry.gallery.ml

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    private val s = Synth(9)
    private val asha = s.unit()
    private val rohan = s.unit()
    private val dir: File = Files.createTempDirectory("people-engine").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun filled(h: EngineHarness): Pair<Long, Long> {
        val batch = (1L..6L).map { p ->
            PhotoOutcome(ScanItem(p, 1), listOf(result(s.face(if (p <= 4) asha else rohan))) + if (p <= 3) listOf(result(s.face(rohan), slot(2))) else emptyList())
        }
        assertTrue(h.engine.applyBatch(h.engine.epoch, batch))
        h.engine.mergePass(h.engine.epoch)
        val people = h.engine.people()
        return people[0].id to people[1].id
    }

    @Test
    fun theInfoSheetSeesOnlyVisiblePeopleInAPhoto() {
        val h = EngineHarness()
        val (a, r) = filled(h)
        // Photo 1 has both people.
        assertEquals(setOf(a, r), h.engine.peopleInPhoto(1).map { it.id }.toSet())
        h.engine.setHidden(r, true)
        assertEquals(listOf(a), h.engine.peopleInPhoto(1).map { it.id })
        assertEquals(h.engine.person(a)!!.photoIds.toSet(), h.engine.photosOfPerson(a))
    }

    @Test
    fun reconcileForgetsNothingBeforeTheLibraryLoadsAndAtOnceAfter() {
        val h = EngineHarness()
        filled(h)
        assertNull(h.engine.reconcile(h.engine.epoch, null))
        assertEquals(6, h.tables.photos.size)
        // Photos 5 and 6 were trashed: gone from People right away, without a scan.
        val view = LibraryView((4L downTo 1L).map { ScanItem(it, 1) }, setOf(1L, 2L, 3L, 4L, 5L, 6L), full = true)
        val plan = h.engine.reconcile(h.engine.epoch, view)!!
        assertEquals(setOf(5L, 6L), plan.toForget)
        assertTrue(plan.toScan.isEmpty())
        assertEquals(4, h.tables.photos.size)
        assertEquals(listOf(4, 3), h.engine.people().map { it.photoCount })
        // A second call with the same view changes nothing (no refresh loop).
        val v = h.engine.version.value
        h.engine.reconcile(h.engine.epoch, view)
        assertEquals(v, h.engine.version.value)
    }

    @Test
    fun anEmptyLibraryReadKeepsFacesNamesAndCorrections() {
        val h = EngineHarness()
        val (a, r) = filled(h)
        h.engine.rename(a, "Asha")
        h.engine.notThisPerson(r, h.engine.person(r)!!.photoIds.take(1))
        val links = h.tables.links
        // The shell's library came back empty (a null cursor reads as no photos), with full access.
        val plan = h.engine.reconcile(h.engine.epoch, LibraryView(emptyList(), emptySet(), full = true))!!
        assertTrue(plan.toForget.isEmpty())
        assertNull("nothing is due, so nothing needs holding", plan.hold)
        assertEquals(6, h.tables.photos.size)
        assertEquals("Asha", h.engine.person(a)!!.summary.name)
        assertEquals(links, h.tables.links)
        assertTrue("a failed read starts no timer", FaceStore(h.tables, h.cipher).missingSince.isEmpty())
    }

    @Test
    fun heldPhotosAreForgottenOnlyWhenAsked() {
        val day = 86_400_000L
        val h = EngineHarness(now = 1_000 * day)
        filled(h)
        // Deleted elsewhere (full access): kept for the grace, not forgotten at once.
        val other = LibraryView(listOf(ScanItem(99, 1)), setOf(99L), full = true)
        assertTrue(h.engine.reconcile(h.engine.epoch, other)!!.toForget.isEmpty())
        assertEquals(6, h.tables.photos.size)
        // 30 days on, a read comes back empty: what is due is held, with one log line.
        h.now += ForgetGuard.PARTIAL_GRACE_MS
        val empty = LibraryView(emptyList(), emptySet(), full = true)
        val held = h.engine.reconcile(h.engine.epoch, empty)!!
        assertEquals(HoldReason.EMPTY_LIBRARY, held.hold)
        assertEquals(6, held.held.size)
        assertEquals(6, h.tables.photos.size)
        assertEquals(1, h.logs.size)
        assertTrue(h.logs.single(), h.logs.single().startsWith("reconcile: "))
        // The same view again (every library tick re-reconciles) logs nothing new.
        h.engine.reconcile(h.engine.epoch, empty)
        assertEquals(1, h.logs.size)
        val plan = h.engine.reconcile(h.engine.epoch, empty, forgetHeld = true)!!
        assertEquals((1L..6L).toSet(), plan.toForget)
        assertTrue(h.tables.photos.isEmpty())
        assertTrue(h.engine.people().isEmpty())
    }

    @Test
    fun aMemoryCardThatIsOutKeepsItsFacesAcrossRestartsAndLongPastTheGrace() {
        val day = 86_400_000L
        val both = setOf("external_primary", "1234-5678")
        val h = EngineHarness(now = 1_000 * day)
        filled(h)
        h.engine.reconcile(h.engine.epoch, LibraryView((6L downTo 1L).map { ScanItem(it, 1) }, (1L..6L).toSet(), full = true, volumes = both))
        // Photos 5 and 6 live on the card; it is out from now on.
        val out = LibraryView((4L downTo 1L).map { ScanItem(it, 1) }, (1L..4L).toSet(), full = true, volumes = setOf("external_primary"))
        assertTrue(h.engine.reconcile(h.engine.epoch, out)!!.toForget.isEmpty())
        // A new process 90 days later: the card is still remembered, so the faces stay.
        val h2 = EngineHarness(tables = h.tables, cipher = h.cipher, now = h.now + 90 * day)
        val plan = h2.engine.reconcile(h2.engine.epoch, out)!!
        assertTrue(plan.toForget.isEmpty())
        assertEquals(HoldReason.VOLUME_MISSING, plan.hold)
        assertEquals(setOf(5L, 6L), plan.held)
        assertEquals(6, h2.tables.photos.size)
        assertEquals(both, FaceStore(h2.tables, h2.cipher).knownVolumes)
    }

    @Test
    fun thePartialAccessGraceCountsFromTheFirstSightingAcrossRestarts() {
        val day = 86_400_000L
        val h = EngineHarness(now = 1_000 * day)
        filled(h)
        // Selected photos only: 5 and 6 are out of sight (deleted elsewhere, or unselected).
        val view = LibraryView((4L downTo 1L).map { ScanItem(it, 1) }, (1L..4L).toSet(), full = false)
        assertTrue(h.engine.reconcile(h.engine.epoch, view)!!.toForget.isEmpty())
        // A new process 30 days later: the timer was stored, so the photos are due now.
        val h2 = EngineHarness(tables = h.tables, cipher = h.cipher, now = h.now + ForgetGuard.PARTIAL_GRACE_MS)
        assertEquals(setOf(5L, 6L), h2.engine.reconcile(h2.engine.epoch, view)!!.toForget)
        assertEquals(4, h2.tables.photos.size)
        assertTrue(FaceStore(h2.tables, h2.cipher).missingSince.isEmpty())
    }

    @Test
    fun readingWhileOffOpensNothing() {
        val h = EngineHarness(enabled = false)
        assertTrue(h.engine.people().isEmpty())
        assertTrue(h.engine.markers().isEmpty())
        assertNull(h.engine.rename(1, "x"))
        assertEquals(0, h.opens)
        assertFalse(h.engine.isOpen)
    }

    @Test
    fun releaseLetsGoOfTheFacesAndTheNextReadLoadsTheSame() {
        // Review 12-31 (C4): the grouping stayed on the heap for the life of the process once People was used.
        var loads = 0
        val tables = InMemoryFaceTables()
        val cipher = testCipher()
        val engine = PeopleEngine(enabled = { true }, openStore = { FaceStore(tables, cipher) }, onLoaded = { loads++ })
        val h = EngineHarness(tables = tables, cipher = cipher)
        val (a, r) = filled(h)
        h.engine.rename(a, "Asha")
        val undo = h.engine.merge(a, listOf(r))!!
        val before = h.engine.people()
        val markers = h.engine.markers()

        assertTrue(h.engine.release())
        assertFalse(h.engine.isOpen)
        assertTrue("the store is closed, not left open", tables.closed)
        assertTrue("nothing held: nothing to do, still true", h.engine.release())

        tables.closed = false
        assertEquals(before, h.engine.people())
        assertEquals(markers, h.engine.markers())
        assertEquals(2, h.opens)
        // An Undo from before the release still works on what was loaded again.
        assertTrue(h.engine.undo(undo))
        assertEquals(listOf(5, 4), h.engine.people().map { it.photoCount })
        assertEquals("Asha", h.engine.person(a)!!.summary.name)

        // The owner is told at each load, so it can let go again later.
        assertEquals(0, loads)
        engine.people()
        assertEquals(1, loads)
        engine.people()
        assertEquals(1, loads)
    }

    @Test
    fun theRuntimeLetsGoOnAShortageAndWhenIdleOffTheTrimmingThread() {
        val src = java.io.File("src/main/kotlin/com/markfoundry/gallery/ml/PeopleRuntime.kt").readText()
        assertTrue("Perf.onShortage { scope.launch { engine.release() } }" in src)
        assertTrue("onLoaded = ::releaseWhenIdle" in src)
        assertTrue("while (Perf.appVisible || !engine.release(IDLE_MS))" in src)
    }

    @Test
    fun releaseWaitsUntilNothingUsedTheFacesForTheIdleTime() {
        val h = EngineHarness(now = 1_000)
        filled(h)
        h.now = 60_999
        assertFalse("used 59,999 ms ago", h.engine.release(idleMs = 60_000))
        assertTrue(h.engine.isOpen)
        h.engine.people()
        h.now = 120_998
        assertFalse("a read counts as use", h.engine.release(idleMs = 60_000))
        h.now = 120_999
        assertTrue(h.engine.release(idleMs = 60_000))
        assertFalse(h.engine.isOpen)
    }

    @Test
    fun aScanWriteAfterAReleaseLoadsAndGoesOn() {
        val h = EngineHarness()
        filled(h)
        h.engine.release()
        h.tables.closed = false
        assertTrue(h.engine.applyBatch(h.engine.epoch, listOf(PhotoOutcome(ScanItem(7, 1), listOf(result(s.face(asha)))))))
        assertEquals(7, h.tables.photos.size)
        assertEquals(listOf(5, 5), h.engine.people().map { it.photoCount })
    }

    @Test
    fun actionsPersistAndUndoRestoresThem() {
        val h = EngineHarness()
        val (a, r) = filled(h)
        assertEquals(listOf(5, 4), h.engine.people().map { it.photoCount })
        val v = h.engine.version.value
        h.engine.rename(a, "Asha")
        assertTrue(h.engine.version.value > v)
        val undo = h.engine.merge(a, listOf(r))!!
        assertEquals(1, h.engine.people().size)
        assertEquals(6, h.engine.people().single().photoCount)
        assertTrue(h.engine.undo(undo))
        assertEquals(listOf(5, 4), h.engine.people().map { it.photoCount })
        // What is stored matches what is shown: a fresh engine on the same tables agrees.
        val h2 = EngineHarness(tables = h.tables, cipher = h.cipher)
        assertEquals(h.engine.people(), h2.engine.people())
        assertEquals("Asha", h2.engine.person(a)!!.summary.name)
    }

    @Test
    fun notThisPersonFromThePersonPageUsesPhotos() {
        val h = EngineHarness()
        val (a, _) = filled(h)
        val detail = h.engine.person(a)!!
        assertEquals(5, detail.photoIds.size)
        val chosen = detail.photoIds.take(2)
        h.engine.notThisPerson(a, chosen)
        val after = h.engine.person(a)!!
        assertEquals(3, after.photoIds.size)
        assertTrue(after.photoIds.none { it in chosen })
        assertEquals(2, h.tables.links.size)
    }

    @Test
    fun moveToANewPersonMakesAShownGroupBelowTheMinimum() {
        val h = EngineHarness()
        val (a, _) = filled(h)
        val photo = h.engine.person(a)!!.photoIds.first()
        h.engine.moveToPerson(a, listOf(photo), null)
        val made = h.engine.people().single { it.photoCount == 1 }
        assertTrue(made.userMade)
    }

    @Test
    fun removingTheLastPhotosOfAPersonDeletesThePerson() {
        val h = EngineHarness()
        val (_, r) = filled(h)
        h.engine.notThisPerson(r, h.engine.person(r)!!.photoIds)
        assertNull(h.engine.person(r))
    }

    @Test
    fun anUndoFromBeforeAWipeDoesNothing() {
        val h = EngineHarness()
        val (a, _) = filled(h)
        val undo = h.engine.rename(a, "Asha")!!
        h.engine.wipe { h.tables = InMemoryFaceTables() }
        assertFalse(h.engine.undo(undo))
        assertTrue(h.tables.persons.isEmpty())
    }

    @Test
    fun eraseAllRunsInASafeOrderAndHealsLeftovers() {
        val events = ArrayList<String>()
        val prefs = PeoplePrefsFile(File(dir, "people.json"))
        prefs.update(Consent::turnOn)
        val wrapper = FakeKeyWrapper()
        val keys = DataKeyFile(File(dir, "face.key"), wrapper)
        keys.loadOrCreate()
        val h = EngineHarness()
        val engine = PeopleEngine(
            enabled = { prefs.value.enabled },
            openStore = {
                events += "open"
                FaceStore(h.tables, h.cipher)
            },
        )
        engine.people()
        var dbExists = true
        val eraser = FaceDataEraser(
            prefs, engine, keys,
            cancelScans = { events += "cancel(enabled=${prefs.value.enabled})" },
            deleteDatabase = {
                events += "delete(open=${engine.isOpen})"
                dbExists = false
            },
            databaseExists = { dbExists },
        )
        eraser.eraseAll()
        assertEquals(listOf("open", "cancel(enabled=false)", "delete(open=false)"), events)
        assertFalse(PeoplePrefsFile(File(dir, "people.json")).value.enabled)
        assertFalse(keys.exists())
        assertTrue(wrapper.destroyed)
        assertTrue(h.tables.closed)
        // Nothing reopens it while People is off.
        assertTrue(engine.people().isEmpty())
        assertEquals(1, events.count { it == "open" })
        // A crash after consent went off but before the files went: the next start finishes it.
        dbExists = true
        assertTrue(eraser.healIfNeeded())
        assertFalse(dbExists)
        assertFalse(eraser.healIfNeeded())
    }

    @Test
    fun turningPeopleOnAgainStartsFromZero() {
        val h = EngineHarness()
        val (a, _) = filled(h)
        h.engine.rename(a, "Asha")
        h.enabled = false
        h.engine.wipe { h.tables = InMemoryFaceTables() }
        h.enabled = true
        assertTrue(h.engine.people().isEmpty())
        assertTrue(h.engine.namedPeople().isEmpty())
        assertNotNull(h.engine.markers())
        assertTrue(h.engine.markers().isEmpty())
    }
}
