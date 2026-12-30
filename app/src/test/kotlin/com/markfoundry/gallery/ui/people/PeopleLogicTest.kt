package com.markfoundry.gallery.ui.people

import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.ml.PersonSummary
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleLogicTest {
    private val us = Locale.US

    private fun p(id: Long, name: String?, count: Int) = PersonSummary(id, name, count, hidden = false, userMade = name != null, coverFaceId = null, reviewCount = 0)

    @Test
    fun mostPhotographedFirstAndNamedBeforeUnnamedOnTies() {
        val sorted = PeopleOrder.sort(listOf(p(1, null, 10), p(2, "Rohan", 10), p(3, "Asha", 50), p(4, null, 3), p(5, "Dev", 10)))
        assertEquals(listOf(3L, 5L, 2L, 1L, 4L), sorted.map { it.id })
    }

    @Test
    fun theNameFilterFindsNamedPeopleOnly() {
        val people = listOf(p(1, "Asha", 5), p(2, null, 9), p(3, "Nasha", 4))
        assertEquals(listOf(1L, 3L), PeopleOrder.filter(people, " ASHA ").map { it.id })
        assertEquals(people, PeopleOrder.filter(people, "  "))
        assertTrue(PeopleOrder.filter(people, "zed").isEmpty())
    }

    @Test
    fun mergingKeepsANameWhenAnyoneHasOne() {
        assertEquals(2L, PeopleOrder.mergeTarget(listOf(p(1, null, 90), p(2, "Asha", 10), p(3, "Maa", 5)))?.id)
        assertEquals(1L, PeopleOrder.mergeTarget(listOf(p(1, null, 90), p(4, null, 10)))?.id)
        assertNull(PeopleOrder.mergeTarget(emptyList()))
    }

    @Test
    fun aPersonChipInDetailsIsReadAsTheNameThenWhatItDoes() {
        // U07: the name first (the person, not how the group was made), then the action; the action does not repeat the name.
        assertEquals("Asha", PeopleText.displayName("Asha"))
        assertEquals("Unnamed person", PeopleText.displayName(null))
        assertFalse(PeopleText.OPEN_PHOTOS.contains("Asha"))
    }

    @Test
    fun aPersonPageLeavesWhenTheAnswerIsNobody() {
        // A chip opened a person merged away since (never loaded) must close, not show an empty "Unnamed person" page.
        assertTrue(PeopleText.pageLeaves(answered = true, found = false, left = false))
        assertFalse(PeopleText.pageLeaves(answered = false, found = false, left = false))
        assertFalse(PeopleText.pageLeaves(answered = true, found = true, left = false))
        // A version tick while the page animates out: no second message, no second pop of the screen under it.
        assertFalse("once", PeopleText.pageLeaves(answered = true, found = false, left = true))
    }

    @Test
    fun copyFollowsTheDesign() {
        assertEquals("Asha, 1,204 photos", PeopleText.cell(p(1, "Asha", 1204), us))
        assertEquals("Unnamed person, 122 photos, add name", PeopleText.cell(p(2, null, 122), us))
        assertEquals("1 photo", PeopleText.photos(1, us))
        assertEquals("Review 12 suggestions", PeopleText.review(12))
        assertEquals("Review 1 suggestion", PeopleText.review(1))
        assertEquals("Merge these 3 people?", PeopleText.mergeTitle(3))
        assertEquals("Not Asha", PeopleText.notThis("Asha"))
        assertEquals("Not this person", PeopleText.notThis(null))
        assertEquals("Is this Asha?", PeopleText.reviewTitle("Asha"))
        assertEquals("Is this the same person?", PeopleText.reviewTitle(null))
        assertEquals("Removed 4 photos from Asha", PeopleText.removedPhotos(4, "Asha"))
        assertEquals("Merged with Asha", PeopleText.merged("Asha"))
        assertEquals("Thanks. Grouping for Asha is up to date.", PeopleText.allDone("Asha"))
        assertEquals("2 people hidden", PeopleText.hidden(2))
        assertEquals("Added to Asha", PeopleText.answered(true, "Asha"))
        assertEquals("Removed", PeopleText.answered(false, null))
    }

    @Test
    fun yearRangeSkipsUndatedPhotos() {
        fun ms(y: Int) = LocalDate.of(y, 6, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals("2019 to 2026", PeopleText.years(listOf(ms(2026), 0L, ms(2019), ms(2024)), ZoneOffset.UTC))
        assertEquals("2025", PeopleText.years(listOf(ms(2025), ms(2025)), ZoneOffset.UTC))
        assertNull(PeopleText.years(listOf(0L), ZoneOffset.UTC))
    }

    @Test
    fun typingAnExistingNameOffersAMergeInsteadOfADuplicate() {
        val named = listOf(p(1, "Asha", 50), p(2, "Natasha", 80), p(3, "Rohan", 10), p(9, "Asha K", 5))
        // Names that start with the text come first, then the most photographed.
        assertEquals(listOf(1L, 9L, 2L), NameMatch.suggestions("as", named, excluding = 7).map { it.id })
        assertEquals(listOf(9L, 2L), NameMatch.suggestions("as", named, excluding = 1).map { it.id })
        assertEquals(1L, NameMatch.clash("  asha ", named, excluding = 7)?.id)
        assertNull(NameMatch.clash("Asha", named, excluding = 1))
        assertNull(NameMatch.clash("Ash", named, excluding = 7))
        assertEquals("Asha K", NameMatch.normalized("  Asha   K "))
        assertNull(NameMatch.normalized("   "))
    }

    @Test
    fun swipeAnswersPastTheThresholdOrOnAFling() {
        val w = 600f
        val fling = 2600f
        assertEquals(true, ReviewSwipe.decide(250f, 0f, w, fling))
        assertEquals(false, ReviewSwipe.decide(-250f, 0f, w, fling))
        assertNull(ReviewSwipe.decide(100f, 500f, w, fling))
        // A fast flick counts even when short, but only in the direction it was dragged.
        assertEquals(true, ReviewSwipe.decide(40f, 3000f, w, fling))
        assertNull(ReviewSwipe.decide(40f, -3000f, w, fling))
        assertEquals(0f, ReviewSwipe.tilt(0f, w), 0f)
        assertEquals(8f, ReviewSwipe.tilt(10_000f, w), 0f)
        assertEquals(-8f, ReviewSwipe.tilt(-10_000f, w), 0f)
    }

    @Test
    fun theBackStackStartsWhereAskedAndLeavesFromItsRoot() {
        assertEquals(listOf("grid"), PeopleStack.initial(null, review = false))
        assertEquals(listOf("person:7:0"), PeopleStack.initial(7, review = false))
        assertEquals(listOf("person:7:0", "review:7"), PeopleStack.initial(7, review = true))
        assertEquals(PeopleStack.Screen.Person(7, focusName = true), PeopleStack.parse(PeopleStack.person(7, focusName = true)))
        assertEquals(PeopleStack.Screen.Review(7), PeopleStack.parse("review:7"))
        assertEquals(PeopleStack.Screen.Grid, PeopleStack.parse("person:x"))
        assertEquals(listOf("grid"), PeopleStack.pop(listOf("grid", "settings")))
        assertNull(PeopleStack.pop(listOf("grid")))
        // Settings must open even without models (it is how People is turned off); nothing else can.
        assertFalse(PeopleStack.needsModels(PeopleStack.SETTINGS))
        assertTrue(PeopleStack.needsModels(PeopleStack.HIDDEN))
        assertTrue(PeopleStack.needsModels(PeopleStack.GRID))
    }

    @Test
    fun libraryCardSaysWhatIsTrue() {
        assertEquals("Models not installed", PeopleToolStatus.line(ModelStatus.MISSING, scanning = false, done = 0, total = 0, people = 0, locale = us))
        assertEquals("Not working", PeopleToolStatus.line(ModelStatus.BROKEN, scanning = false, done = 0, total = 0, people = null, locale = us))
        assertEquals("Scanning 26%", PeopleToolStatus.line(ModelStatus.READY, scanning = true, done = 4120, total = 15312, people = 8, locale = us))
        assertEquals("8 people", PeopleToolStatus.line(ModelStatus.READY, scanning = false, done = 0, total = 0, people = 8, locale = us))
        assertEquals("1 person", PeopleToolStatus.line(ModelStatus.READY, scanning = false, done = 0, total = 0, people = 1, locale = us))
        assertEquals("No people yet", PeopleToolStatus.line(ModelStatus.READY, scanning = false, done = 0, total = 0, people = 0, locale = us))
        assertNull(PeopleToolStatus.line(null, scanning = false, done = 0, total = 0, people = null, locale = us))
    }

    @Test
    fun searchMatchesNamesAndPutsWordStartsFirst() {
        val people = listOf(p(1, "Natasha", 90), p(2, "Asha", 10), p(3, null, 300), p(4, "Big Ash", 5))
        assertEquals(listOf(2L, 4L), PeopleSearch.matches("ash", people).map { it.id })
        assertEquals(listOf(2L, 4L, 1L), PeopleSearch.matches("ash", people, max = 6).map { it.id })
        assertTrue(PeopleSearch.matches(" ", people).isEmpty())
        // The start row: named people first (most photos first), unnamed after them.
        assertEquals(listOf(1L, 2L, 4L, 3L), PeopleSearch.row(people).map { it.id })
    }

    @Test
    fun firstLoadStaggersAndLaterArrivalsDoNot() {
        assertEquals(0L, Arrivals.delayMs(0, firstLoad = true))
        assertEquals(90L, Arrivals.delayMs(3, firstLoad = true))
        assertEquals(Arrivals.MAX_STEPS * Arrivals.STEP_MS, Arrivals.delayMs(40, firstLoad = true))
        assertEquals(0L, Arrivals.delayMs(5, firstLoad = false))
    }

    @Test
    fun turningOffAsksOnlyWhenThereIsFaceData() {
        assertFalse(turnOffNeedsConfirm(0))
        assertTrue(turnOffNeedsConfirm(1))
    }
}
