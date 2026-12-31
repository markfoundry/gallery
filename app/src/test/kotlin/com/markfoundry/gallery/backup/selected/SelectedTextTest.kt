package com.markfoundry.gallery.backup.selected

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The words of "Back up" for a selection ([SelectedText]), as docs/BACKUP_SELECTED.md lists them. */
class SelectedTextTest {
    private val uk = Locale.UK

    private fun item(id: Long) = SelectedItem(id, "DCIM/Camera/IMG_$id.jpg", 4_000_000, 1)

    private fun sorted(photos: Int, videos: Int = 0, already: Int = 0, tooBig: Int = 0, refused: Map<Long, SelectedRefusal> = emptyMap()) = Sorted(
        items = (1L..(photos + videos)).map(::item), photos = photos, videos = videos, bytes = (photos + videos) * 4_000_000L,
        already = (101L..100L + already).toList(), tooBig = (201L..200L + tooBig).toList(), refused = refused,
    )

    private fun go(s: Sorted, queued: Boolean = false, waitsForWifi: Boolean = false) = AskPlan.Go(s, queued, mobileData = false, waitsForWifi = waitsForWifi)

    @Test
    fun theSnackbarSaysWhatIsBackedUpInOneLine() {
        assertEquals("Backing up 12 photos", SelectedText.started(go(sorted(12)), uk))
        assertEquals("Backing up 1 photo", SelectedText.started(go(sorted(1)), uk))
        assertEquals("Backing up 1 video", SelectedText.started(go(sorted(0, 1)), uk))
        assertEquals("Backing up 1,200 photos, 3 videos", SelectedText.started(go(sorted(1200, 3)), uk))
    }

    @Test
    fun itSaysHowManyWereAlreadyBackedUp() {
        assertEquals("Backing up 5 photos. 2 were already backed up.", SelectedText.started(go(sorted(5, already = 2)), uk))
        assertEquals("Backing up 5 photos. 1 was already backed up.", SelectedText.started(go(sorted(5, already = 1)), uk))
    }

    @Test
    fun aSelectionQueuedBehindARunSaysSo() {
        assertEquals("12 photos will be backed up after the backup that is running", SelectedText.started(go(sorted(12), queued = true), uk))
        assertEquals("1 photo will be backed up after the backup that is running. 3 were already backed up.", SelectedText.started(go(sorted(1, already = 3), queued = true), uk))
    }

    @Test
    fun aSelectionThatWaitsForWifiSaysSo() {
        assertEquals("12 photos will be backed up on Wi-Fi", SelectedText.started(go(sorted(12), waitsForWifi = true), uk))
    }

    @Test
    fun whatWasLeftOutIsSaidWithItsReason() {
        val refused = mapOf(1L to SelectedRefusal.COVERED, 2L to SelectedRefusal.COVERED, 3L to SelectedRefusal.IN_TRASH)
        assertEquals(
            "Backing up 4 photos. 2 are blurred and were left out: show them first. 1 is in the Trash and was left out.",
            SelectedText.started(go(sorted(4, refused = refused)), uk),
        )
        assertEquals(
            "Backing up 4 photos. 1 is too big for this destination.",
            SelectedText.started(go(sorted(4, tooBig = 1)), uk),
        )
    }

    @Test
    fun nothingToDoSaysWhy() {
        assertEquals("Already backed up", SelectedText.nothing(sorted(0, already = 1), uk))
        assertEquals("All 7 are already backed up", SelectedText.nothing(sorted(0, already = 7), uk))
        assertEquals("Not backed up. It is blurred: show it first.", SelectedText.nothing(sorted(0, refused = mapOf(1L to SelectedRefusal.COVERED)), uk))
        assertEquals(
            "Nothing to back up. 2 were already backed up. 3 are blurred and were left out: show them first.",
            SelectedText.nothing(sorted(0, already = 2, refused = (1L..3L).associateWith { SelectedRefusal.COVERED }), uk),
        )
        assertEquals("Not backed up. It was not saved to your library.", SelectedText.nothing(sorted(0, refused = mapOf(-1L to SelectedRefusal.NOT_IN_LIBRARY)), uk))
        assertEquals("Not backed up. It is a copy in the backup's own folder.", SelectedText.nothing(sorted(0, refused = mapOf(1L to SelectedRefusal.BACKUP_FOLDER)), uk))
        assertEquals("Not backed up. It was deleted from the cloud.", SelectedText.nothing(sorted(0, refused = mapOf(1L to SelectedRefusal.DELETED_FROM_CLOUD)), uk))
        assertEquals(
            "Nothing to back up. 2 were deleted from the cloud and were left out.",
            SelectedText.nothing(sorted(0, refused = (1L..2L).associateWith { SelectedRefusal.DELETED_FROM_CLOUD }), uk),
        )
    }

    @Test
    fun theMobileDataQuestionSaysTheSizeInWords() {
        assertEquals("Use mobile data?", SelectedText.MOBILE_TITLE)
        assertEquals("The phone is on mobile data. Backing up 12 photos sends about 48.0 MB.", SelectedText.mobileBody(sorted(12), uk))
        assertEquals("Use mobile data", SelectedText.MOBILE_YES)
        assertEquals("Wait for Wi-Fi", SelectedText.MOBILE_NO)
    }

    @Test
    fun theCardOnTheBackUpPageCountsWhatIsLeftAndWhatFailed() {
        fun set(pending: Int, failed: Map<Long, SelectedFailure> = emptyMap(), total: Int = pending + failed.size) = SelectedSet(
            listOf(SelectedRequest("r1", "t", total, 0, false, 1)),
            (1L..pending).map { SelectedRow("r1", item(it)) } + failed.map { (id, why) -> SelectedRow("r1", item(id), why) },
        )
        assertNull("nothing waits and nothing failed: no card", SelectedText.card(set(0), "t", running = false, queued = false, locale = uk))
        val waiting = SelectedText.card(set(5, total = 12), "t", running = false, queued = false, locale = uk)!!
        assertEquals("5 selected items are not backed up yet", waiting.line)
        assertEquals(SelectedText.BACK_UP, waiting.action)
        val going = SelectedText.card(set(5, total = 12), "t", running = true, queued = false, locale = uk)!!
        assertEquals("Backing up your selection: 5 to go", going.line)
        assertNull(going.action)
        val queued = SelectedText.card(set(1), "t", running = false, queued = true, locale = uk)!!
        assertEquals("1 selected item is waiting to be backed up", queued.line)
        assertNull(queued.action)
        val failed = SelectedText.card(set(0, mapOf(7L to SelectedFailure.NOT_COPIED, 8L to SelectedFailure.GONE, 9L to SelectedFailure.GONE)), "t", running = false, queued = false, locale = uk)!!
        assertEquals("3 selected items were not backed up: 1 could not be copied, 2 are no longer on this phone", failed.line)
        assertEquals(SelectedText.RETRY, failed.action)
        val tooBig = SelectedText.card(set(0, mapOf(7L to SelectedFailure.TOO_BIG)), "t", running = false, queued = false, locale = uk)!!
        assertEquals("1 selected item was not backed up: 1 is too big for this destination", tooBig.line)
        val sent = SelectedSet(listOf(SelectedRequest("r1", "t", 2, 0, false, 1)), listOf(SelectedRow("r1", item(1), uploaded = true), SelectedRow("r1", item(2), SelectedFailure.NOT_COPIED)))
        val notListed = SelectedText.card(sent, "t", running = false, queued = false, locale = uk)!!
        assertEquals("1 selected item was sent, but the cloud backup's list of files could not be updated. Not backed up yet: a restore would not find it.", notListed.line)
        assertEquals(SelectedText.RETRY, notListed.action)
        assertEquals("Updating the cloud backup's list for 1 selected item", SelectedText.card(sent, "t", running = true, queued = false, locale = uk)!!.line)
        // Sent by a run that was killed before it asked the index: nothing is said to have failed, and Back up goes on.
        val neverAsked = SelectedText.card(sent.copy(unasked = setOf("t")), "t", running = false, queued = false, locale = uk)!!
        assertEquals("1 selected item is not backed up yet", neverAsked.line)
        assertEquals(SelectedText.BACK_UP, neverAsked.action)
        assertEquals("Updating the cloud backup's list for 1 selected item", SelectedText.card(sent.copy(unasked = setOf("t")), "t", running = false, queued = true, locale = uk)!!.line)
        assertNull("another destination's set says nothing here", SelectedText.card(set(3), "other", running = false, queued = false, locale = uk))
    }

    @Test
    fun noWordIsAnEmDashOrSpeltTheAmericanWay() {
        val all = listOf(SelectedText.MENU, SelectedText.MOBILE_TITLE, SelectedText.MOBILE_YES, SelectedText.MOBILE_NO, SelectedText.OPEN, SelectedText.NO_DESTINATION, SelectedText.NO_ROOM, SelectedText.RETRY, SelectedText.BACK_UP, SelectedText.FORGET, SelectedText.CARD_TITLE)
        for (s in all) {
            assertFalse(s, 0x2014.toChar() in s)
            assertFalse(s, "favorite" in s.lowercase())
        }
    }
}
