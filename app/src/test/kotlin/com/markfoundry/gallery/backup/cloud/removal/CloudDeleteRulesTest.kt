package com.markfoundry.gallery.backup.cloud.removal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the delete screens that decide something: the typed count, where a deleted item is, what can still be done for it. */
class CloudDeleteRulesTest {
    private val day = CloudDeleteRules.DAY_MS
    private val now = 1_800_000_000_000L
    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    @Test
    fun onlyTheExactCountInDigitsPasses() {
        assertTrue(CloudDeleteRules.typedMatches("12", 12))
        assertTrue("spaces around it do not matter", CloudDeleteRules.typedMatches(" 12 ", 12))
        for (wrong in listOf("", " ", "1", "13", "120", "twelve", "-12", "+12", "12.0", "1 2", "12a", "99999999999999999999")) assertFalse(wrong, CloudDeleteRules.typedMatches(wrong, 12))
        assertTrue("a leading zero is still the number", CloudDeleteRules.typedMatches("012", 12))
    }

    @Test
    fun nothingChosenCanNeverBeConfirmed() {
        for (typed in listOf("", "0", "00", "1")) assertFalse(typed, CloudDeleteRules.mayConfirm(0, typed))
        assertFalse("a negative count is nothing", CloudDeleteRules.mayConfirm(-1, "-1"))
    }

    @Test
    fun everyDeleteAndEveryEraseAsksForTheTypedCount() {
        // One item, all on this phone: still not one tap.
        assertFalse(CloudDeleteRules.mayConfirm(1, ""))
        assertTrue(CloudDeleteRules.mayConfirm(1, "1"))
        assertFalse("the count of another selection", CloudDeleteRules.mayConfirm(4_000, "400"))
        assertTrue(CloudDeleteRules.mayConfirm(4_000, "4000"))
    }

    @Test
    fun aLargePartIsMoreThanFiveHundredOrMoreThanAQuarter() {
        assertFalse(CloudDeleteRules.largePart(500, 10_000))
        assertTrue(CloudDeleteRules.largePart(501, 10_000))
        assertFalse(CloudDeleteRules.largePart(25, 100))
        assertTrue(CloudDeleteRules.largePart(26, 100))
        assertFalse("a library of unknown size says nothing", CloudDeleteRules.largePart(3, 0))
    }

    @Test
    fun theDaysLeftAreWholeDaysAndNeverNoneWhileHeld() {
        assertEquals(30, CloudDeleteRules.daysLeft(now + 30 * day, now))
        assertEquals(30, CloudDeleteRules.daysLeft(now + 29 * day + 1, now))
        assertEquals(1, CloudDeleteRules.daysLeft(now + 1, now))
    }

    @Test
    fun whereADeletedItemIsDecidesWhatCanBeDone() {
        // Held: the time has not come. A time equal to the clock is due, not held.
        assertEquals(HeldKind.HELD, CloudDeleteRules.kindOf(now + 1, now, erased = false, kept = false, onPhone = false))
        assertEquals(HeldKind.BEING_ERASED, CloudDeleteRules.kindOf(now, now, erased = false, kept = false, onPhone = false))
        assertEquals(HeldKind.BEING_ERASED, CloudDeleteRules.kindOf(now - day + 1, now, erased = false, kept = false, onPhone = true))
        assertEquals(HeldKind.DUE, CloudDeleteRules.kindOf(now - day, now, erased = false, kept = false, onPhone = true))
        assertEquals(HeldKind.KEPT, CloudDeleteRules.kindOf(now - day, now, erased = false, kept = true, onPhone = false))
        assertEquals("kept says nothing during the first day", HeldKind.BEING_ERASED, CloudDeleteRules.kindOf(now - 1, now, erased = false, kept = true, onPhone = false))
        // Erased: listed only for the file still on this phone, whatever its times say.
        assertEquals(HeldKind.ERASED_ON_PHONE, CloudDeleteRules.kindOf(now + day, now, erased = true, kept = true, onPhone = true))
        assertNull(CloudDeleteRules.kindOf(now - 9 * day, now, erased = true, kept = false, onPhone = false))
    }

    private fun item(kind: HeldKind, phoneKey: String? = null, againAsked: Boolean = false, asked: Boolean = false) =
        HeldItem(id(1), now - 5 * day, now + 25 * day, kind, phoneKey = phoneKey, againAsked = againAsked, asked = asked)

    @Test
    fun theButtonsOfEachKind() {
        fun buttons(i: HeldItem) = listOf(i.canPutBack, i.canEraseNow, i.canBackUpAgain)
        assertEquals(listOf(true, true, false), buttons(item(HeldKind.HELD, phoneKey = "k")))
        assertEquals("its time has come: no erase now, a put back while the day lasts", listOf(true, false, false), buttons(item(HeldKind.BEING_ERASED, phoneKey = "k")))
        assertEquals(listOf(true, true, false), buttons(item(HeldKind.KEPT)))
        assertEquals("past the day nothing brings the copy back: only the phone's file can be sent again", listOf(false, false, true), buttons(item(HeldKind.DUE, phoneKey = "k")))
        assertEquals(listOf(false, false, false), buttons(item(HeldKind.DUE)))
        assertEquals(listOf(false, false, true), buttons(item(HeldKind.ERASED_ON_PHONE, phoneKey = "k")))
        assertEquals("asked already", listOf(false, false, false), buttons(item(HeldKind.ERASED_ON_PHONE, phoneKey = "k", againAsked = true)))
        // A request for it waits: no button until it is applied, so nothing is asked twice.
        for (kind in HeldKind.entries) assertEquals(kind.name, listOf(false, false, false), buttons(item(kind, phoneKey = "k", asked = true)))
    }

    @Test
    fun theListKeepsTheLineItShowedAndLeavesOutWhatIsErasedWithNoFileHere() {
        val lines = listOf(
            CloudDeleteRules.Line(id(1), now - day, now + 29 * day),
            CloudDeleteRules.Line(id(2), now - 40 * day, now - 10 * day),
            CloudDeleteRules.Line(id(3), now - 40 * day, now - 10 * day),
            CloudDeleteRules.Line(id(4), now - 31 * day, now - 1000),
            CloudDeleteRules.Line(id(5), now - 2 * day, now + 5 * day),
        )
        val known = CloudDeleteRules.Known(
            erased = setOf(id(2), id(3)),
            phoneKeys = mapOf(id(3) to ("key3" to false), id(1) to ("key1" to false)),
            asked = setOf(id(5)),
            sizes = mapOf(id(1) to (1_000L to true)),
        )
        val shown = CloudDeleteRules.held(lines, known, now)
        assertEquals("erased with no file here is not listed", listOf(id(5), id(1), id(4), id(3)), shown.map { it.id })
        val one = shown.first { it.id == id(1) }
        assertEquals("the line as the list gave it", now - day to now + 29 * day, one.atMs to one.purgeAfterMs)
        assertEquals(1_000L, one.sizeBytes)
        assertEquals(true, one.isVideo)
        assertEquals("key1", one.phoneKey)
        assertNull("a size this phone does not know is not made up", shown.first { it.id == id(4) }.sizeBytes)
        assertTrue(shown.first { it.id == id(5) }.asked)
        assertEquals(HeldKind.ERASED_ON_PHONE, shown.first { it.id == id(3) }.kind)
    }

    @Test
    fun aSumThatWouldLeaveAnItemOutIsNoSum() {
        val sizes = mapOf(id(1) to 10L, id(2) to 20L)
        assertEquals(30L, CloudDeleteRules.bytesOf(listOf(id(1), id(2)), sizes::get))
        assertNull(CloudDeleteRules.bytesOf(listOf(id(1), id(3)), sizes::get))
        assertEquals(0L, CloudDeleteRules.bytesOf(emptyList(), sizes::get))
    }
}
