package com.markfoundry.gallery.ml

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.testItem
import java.io.File
import java.nio.file.Files
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanRulesTest {
    private fun item(id: Long, path: String = "DCIM/Camera/", mime: String = "image/jpeg", trashed: Boolean = false, video: Boolean = false, modified: Long = 100) =
        MediaItem(
            id = id, isVideo = video, mime = mime, name = "x", takenMs = 0, dateSource = DateSource.UNKNOWN, sizeBytes = 5, width = 1, height = 1,
            durationMs = 0, bucket = "b", relativePath = path, favorite = false, expiresSec = if (trashed) 99 else 0, modifiedSec = modified,
        )

    @Test
    fun vaultHiddenTrashAndVideosAreNeverScanned() {
        val hidden = setOf("Pictures/Private/")
        val vault = setOf(4L)
        assertTrue(ScanRules.isScannable(item(1), hidden, vault))
        assertFalse(ScanRules.isScannable(item(2, path = "Pictures/Private/"), hidden, vault))
        assertFalse(ScanRules.isScannable(item(3, trashed = true), hidden, vault))
        assertFalse(ScanRules.isScannable(item(4), hidden, vault))
        assertFalse(ScanRules.isScannable(item(5, video = true, mime = "video/mp4"), hidden, vault))
        assertFalse(ScanRules.isScannable(item(6, mime = "application/octet-stream"), hidden, vault))
    }

    @Test
    fun anEditedPhotoHasANewVersion() {
        assertEquals(100L, ScanRules.version(item(1, modified = 100)))
        assertTrue(ScanRules.version(item(1, modified = 101)) != ScanRules.version(item(1, modified = 100)))
        // No modified time: the size stands in.
        assertEquals(5L, ScanRules.version(item(1, modified = 0)))
    }

    @Test
    fun planScansNewAndChangedAndForgetsWhatLeft() {
        val eligible = listOf(ScanItem(5, 1), ScanItem(4, 2), ScanItem(3, 1), ScanItem(1, 1))
        val markers = mapOf(
            4L to PhotoMarker(4, 1, 1), // edited since
            3L to PhotoMarker(3, 1, 0), // current
            2L to PhotoMarker(2, 1, 2), // trashed or hidden since: still seen
            1L to PhotoMarker(1, 1, 0, failed = true), // unreadable, same version: not retried
            6L to PhotoMarker(6, 1, 1), // deleted since: kept for the grace
        )
        val plan = ScanPlanner.plan(LibraryView(eligible, eligible.map { it.photoId }.toSet() + 2L, full = true), markers, nowMs = 7)
        assertEquals(listOf(5L, 4L), plan.toScan.map { it.photoId })
        assertEquals(setOf(2L), plan.toForget)
        assertEquals(mapOf(6L to 7L), plan.missingSince)
        assertEquals(4, plan.total)
        assertEquals(2, plan.done)
    }

    @Test
    fun partialAccessForgetsOnlyWhatIsSeenButExcluded() {
        val markers = (1L..3L).associateWith { PhotoMarker(it, 1, 1) }
        // Photo 2 is visible but now in a hidden album; photo 3 is simply not selected.
        val view = LibraryView(listOf(ScanItem(1, 1)), seen = setOf(1L, 2L), full = false)
        assertEquals(setOf(2L), ScanPlanner.plan(view, markers).toForget)
        // With full access too, photo 3 (in no list) goes only after the grace (owner decision 25 Dec).
        assertEquals(setOf(2L), ScanPlanner.plan(view.copy(full = true), markers).toForget)
        assertEquals(setOf(2L, 3L), ScanPlanner.plan(view.copy(full = true), markers, mapOf(3L to 0L), nowMs = ForgetGuard.PARTIAL_GRACE_MS).toForget)
    }

    @Test
    fun theViewSeesTrashAndVaultButScansNeither() {
        val v = ScanRules.view(listOf(testItem(1), testItem(2)), listOf(testItem(3)), emptySet(), setOf(2L), full = true)
        assertEquals(listOf(1L), v.eligible.map { it.photoId })
        assertEquals(setOf(1L, 2L, 3L), v.seen)
    }

    @Test
    fun eligibleKeepsLibraryOrderAndSkipsExcluded() {
        val library = listOf(testItem(9), testItem(8, isVideo = true), testItem(7))
        assertEquals(listOf(9L, 7L), ScanRules.eligible(library, emptySet(), emptySet()).map { it.photoId })
        assertEquals(listOf(9L), ScanRules.eligible(library, emptySet(), setOf(7L)).map { it.photoId })
    }

    @Test
    fun consentStateMachine() {
        val start = PeoplePrefs()
        assertFalse(Consent.canScan(start))
        assertTrue(Consent.showConsent(start))
        val declined = Consent.notNow(start)
        assertEquals(ConsentState.DECLINED, declined.consent)
        assertFalse(Consent.canScan(declined))
        // Returning after "Not now" shows the same screen.
        assertTrue(Consent.showConsent(declined))
        val on = Consent.turnOn(declined)
        assertTrue(Consent.canScan(on))
        assertFalse(Consent.showConsent(on))
        // "Not now" never turns People off once it is on; only the delete flow does.
        assertEquals(on, Consent.notNow(on))
        assertFalse(Consent.canScan(Consent.turnedOff(on)))
    }

    @Test
    fun prefsSurviveAndBrokenFilesMeanNotAsked() {
        val p = PeoplePrefs(ConsentState.ENABLED, onlyWhileCharging = false)
        assertEquals(p, PeoplePrefs.fromJson(p.toJson()))
        assertEquals(PeoplePrefs(), PeoplePrefs.fromJson("{not json"))
        assertEquals(PeoplePrefs(), PeoplePrefs.fromJson(null))
        assertEquals(ConsentState.NOT_ASKED, PeoplePrefs.fromJson("""{"consent":"MAYBE"}""").consent)
    }

    @Test
    fun prefsFileWritesBeforeItReturns() {
        val dir = Files.createTempDirectory("people").toFile()
        try {
            val f = File(dir, "people/people.json")
            val store = PeoplePrefsFile(f)
            assertFalse(store.value.enabled)
            store.update(Consent::turnOn)
            assertTrue(PeoplePrefsFile(f).value.enabled)
            store.update(Consent::turnedOff)
            assertFalse(PeoplePrefsFile(f).value.enabled)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun backgroundWaitsForChargerBatteryAndIdleButScanNowDoesNot() {
        assertEquals(ScanConstraints(true, true, true), ScanPolicy.background(onlyWhileCharging = true))
        assertEquals(ScanConstraints(false, true, true), ScanPolicy.background(onlyWhileCharging = false))
        assertEquals(ScanConstraints(false, true, false), ScanPolicy.now())
        assertEquals(200, ScanPolicy.BATCH_SIZE)
    }

    @Test
    fun bannerCopyFollowsTheDesign() {
        val us = Locale.US
        val p = ScanProgress(ScanPhase.RUNNING, 4120, 15312)
        val running = ScanBanner.of(p, running = true, onlyWhileCharging = true, locale = us)!!
        assertEquals("Scanning 4,120 of 15,312", running.title)
        // Design 5.24 said "while it charges"; the pass also waits for an idle phone, so the copy says so (review 25 Dec).
        assertEquals("Runs on this phone while it charges and is not in use.", running.body)
        assertEquals(BannerAction.SCAN_NOW, running.action)
        val paused = ScanBanner.of(p.copy(phase = ScanPhase.IDLE), running = false, onlyWhileCharging = true, locale = us)!!
        assertEquals("Paused at 4,120 of 15,312", paused.title)
        assertEquals("Continues when the phone is charging and not in use.", paused.body)
        val manual = ScanBanner.of(p.copy(manual = true), running = true, onlyWhileCharging = true, locale = us)!!
        assertEquals(BannerAction.PAUSE, manual.action)
        assertEquals(4120f / 15312f, manual.fraction, 1e-6f)
    }

    @Test
    fun backgroundBannerCopyNamesExactlyTheConditionsThePassWaitsFor() {
        val p = ScanProgress(ScanPhase.IDLE, 10, 50)
        for (charging in listOf(true, false)) {
            val c = ScanPolicy.background(charging)
            for (body in listOf(
                ScanBanner.of(p, running = true, onlyWhileCharging = charging)!!.body,
                ScanBanner.of(p, running = false, onlyWhileCharging = charging)!!.body,
            )) {
                assertEquals(body, c.requiresCharging, body.contains("charg"))
                assertEquals(body, c.requiresDeviceIdle, body.contains("not in use"))
            }
        }
    }

    @Test
    fun noBannerWhenDoneOffOrBroken() {
        assertNull(ScanBanner.of(ScanProgress(ScanPhase.DONE, 10, 10), running = false, onlyWhileCharging = true))
        assertNull(ScanBanner.of(ScanProgress(ScanPhase.IDLE, 0, 0), running = false, onlyWhileCharging = true))
        assertNull(ScanBanner.of(ScanProgress(ScanPhase.MODEL_MISSING, 0, 10), running = false, onlyWhileCharging = true))
        assertNull(ScanBanner.of(ScanProgress(ScanPhase.NOT_ENABLED, 0, 10), running = false, onlyWhileCharging = true))
        // Not started yet: the generic "Scanning 0 of N" with Scan now, not "Paused".
        val fresh = ScanBanner.of(ScanProgress(ScanPhase.IDLE, 0, 50), running = false, onlyWhileCharging = true, locale = Locale.US)!!
        assertEquals("Scanning 0 of 50", fresh.title)
    }
}
