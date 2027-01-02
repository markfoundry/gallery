package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareId
import com.markfoundry.sealedbucket.backup.cloud.share.ShareRecord
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Share links' words and rules (sealed-bucket/spec/WEB_SHARING.md section 7): what a row says, that a tier 1 link is never offered Cancel link and says so with its
 * end, that a tier 2 link is offered it only through the service allowed now at its own host, Remove's and Cancel all's questions, Stop using's count,
 * and the consent sheet's exact words. Then the wiring of the pages, read from the source.
 */
class ShareLinksTextTest {
    private val zone = ZoneId.of("Europe/London")
    private val uk = Locale.UK
    private val now = 1_767_004_200_000L // Mon 29 Dec 2025 10:30 London
    private val hour = 3_600_000L
    private val ready = SiteFacts("https://viewer.example", "viewer.example", hasToken = true, serviceReady = true)
    private var seed = 1

    private fun record(tier: ShareTier, end: Long, photos: Int = 3, videos: Int = 1, host: String? = if (tier == ShareTier.SERVICE) "viewer.example" else null, cancelled: Boolean = false) =
        ShareRecord(ShareId.random { ByteArray(it) { (seed++).toByte() } }, ByteArray(32) { 2 }, tier, now - hour, end, photos, videos, "https://viewer.example/#x", host, cancelled)

    @Test
    fun aRowSaysWhatItHoldsItsStateWhenItWasMadeAndWhenItEnds() {
        val r = record(ShareTier.PRESIGNED, now + 24 * hour)
        assertEquals("3 photos, 1 video. Live. Made Mon 29 Dec at 09:30. Ends Tue 30 Dec at 10:30.", ShareLinksText.row(r, now, zone, uk))
        assertEquals("No expiry", ShareLinksText.ends(record(ShareTier.SERVICE, 0), now, zone, uk))
        assertTrue(ShareLinksText.ends(record(ShareTier.PRESIGNED, now - 1), now, zone, uk).startsWith("Ended "))
        assertEquals("Cancelled", ShareLinksText.state(record(ShareTier.SERVICE, 0, cancelled = true).state(now)))
    }

    @Test
    fun aTierOneLinkIsNeverOfferedCancelAndSaysItsEnd() {
        val r = record(ShareTier.PRESIGNED, now + 24 * hour)
        assertFalse(ShareLinksText.canCancel(r, ready, now))
        assertEquals("Cannot be cancelled early, ends on Tue 30 Dec at 10:30", ShareLinksText.cannotCancel(r, ready, now, zone, uk))
        assertEquals("The link keeps working until Tue 30 Dec at 10:30. Remove it from the list?", ShareLinksText.removeQuestion(r, now, zone, uk))
    }

    @Test
    fun aTierTwoLinkIsOfferedCancelOnlyWhileLiveThroughTheServiceAllowedNowAtItsHost() {
        val live = record(ShareTier.SERVICE, 0)
        assertTrue(ShareLinksText.canCancel(live, ready, now))
        assertNull(ShareLinksText.cannotCancel(live, ready, now, zone, uk))
        // The service off, or no site, or another host: not offered, and the row says why.
        val off = ready.copy(serviceReady = false)
        assertFalse(ShareLinksText.canCancel(live, off, now))
        assertEquals("Turn on your share service to cancel it.", ShareLinksText.cannotCancel(live, off, now, zone, uk))
        for (site in listOf(null, ready.copy(viewer = "https://other.example", host = "other.example"))) {
            assertFalse(ShareLinksText.canCancel(live, site, now))
            assertTrue(ShareLinksText.cannotCancel(live, site, now, zone, uk)!!.contains("not set up now"))
        }
        // Ended or cancelled: nothing to cancel, nothing to explain.
        for (r in listOf(record(ShareTier.SERVICE, now - 1), record(ShareTier.SERVICE, 0, cancelled = true))) {
            assertFalse(ShareLinksText.canCancel(r, ready, now))
            assertNull(ShareLinksText.cannotCancel(r, ready, now, zone, uk))
            assertEquals("Remove this link from the list?", ShareLinksText.removeQuestion(r, now, zone, uk))
        }
        assertTrue(ShareLinksText.removeQuestion(live, now, zone, uk).contains("only Cancel all links can end it"))
    }

    @Test
    fun cancelAllSaysHowManyStillWorkAndThatItEndsEveryLinkOfTheService() {
        val records = listOf(
            record(ShareTier.SERVICE, 0), record(ShareTier.SERVICE, now + hour), record(ShareTier.SERVICE, now - 1), record(ShareTier.SERVICE, 0, cancelled = true),
            record(ShareTier.SERVICE, 0, host = "other.example"), record(ShareTier.PRESIGNED, now + hour),
        )
        assertEquals(2, ShareLinksModel.liveThrough(records, "viewer.example", now))
        val q = ShareLinksText.cancelAllQuestion(2)
        assertTrue(q, q.startsWith("2 links on this list through your share service still work."))
        assertTrue(q, "Every link your share service made before now stops working for anyone who opens it from now on" in q)
        // The service refuses new opens at once, but a URL it handed out works until its ten minutes end: no word promises more.
        for (w in listOf(q, ShareLinksText.CANCEL_ONE_BODY, ShareLinksText.CANCELLED)) {
            assertTrue(w, "a page that is already open may keep working for a few minutes" in w.replaceFirstChar { it.lowercase() } || "A page that is already open may keep working for a few minutes" in w)
            assertFalse(w, Regex("""(?i)at once|stops working now""").containsMatchIn(w))
        }
        assertTrue(ShareLinksText.cancelAllQuestion(1).startsWith("1 link on this list"))
    }

    @Test
    fun stopUsingFirstSaysHowManyLinksStillWorkAndThatItDoesNotEndThem() {
        assertEquals("", ShareLinksText.stopUsingLine(0))
        assertTrue(ShareLinksText.stopUsingLine(1).startsWith("1 link you made still works. Stop using does not end it"))
        assertTrue(ShareLinksText.stopUsingLine(4).startsWith("4 links you made still work. Stop using does not end them"))
        assertTrue(ShareLinksText.stopUsingLine(null).contains("cannot be read"))
        // A tier 2 link can still be ended after Stop using: by Cancel all, once the share site is set up again; never "cannot be cancelled any more".
        for (n in listOf(1, 4, null)) {
            val line = ShareLinksText.stopUsingLine(n)
            assertTrue(line, "can no longer cancel links made with your share service one by one; Cancel all links still ends them once your share site is set up again" in line)
            assertFalse(line, "cannot be cancelled any more" in line)
        }
        // Each line runs into the dialog's own words with one space.
        for (n in listOf(1, 4, null)) assertTrue(ShareLinksText.stopUsingLine(n).endsWith(". "))
    }

    @Test
    fun theConsentSheetNamesTheExactHostAndSaysWhatIsSent() {
        assertEquals("Connect to share.example.net?", ShareLinksText.consentTitle("share.example.net"))
        val body = ShareLinksText.consentBody("share.example.net")
        assertTrue(body, body.startsWith("${AppInfo.NAME} will connect to share.example.net,"))
        assertTrue(body, "the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo" in body)
        assertTrue(body, "internet addresses of the people who open it" in body)
        assertTrue(body, "Nothing is sent until you allow this" in body)
    }

    @Test
    fun aFailedTestOrCancelSaysWhyInPlainWords() {
        assertEquals("Connected. Your share service answered and took the owner token.", ShareLinksText.tested(null))
        assertEquals("Your share service refused the owner token. Check it.", ShareLinksText.tested(ServiceWhy.TOKEN_REFUSED))
        assertEquals("Not cancelled: your share service could not be reached. Try again.", ShareLinksText.cancelFailed(ServiceWhy.UNREACHABLE))
        for (why in ServiceWhy.entries) {
            assertTrue(ShareLinksText.tested(why).isNotBlank())
            assertTrue(ShareLinksText.cancelFailed(why).endsWith("Try again."))
        }
    }

    @Test
    fun anUnreadableListSaysWhatStartingOverDoesToEarlierLinks() {
        assertTrue(ShareLinksText.UNREADABLE.contains("Start a new list"))
        assertTrue(ShareLinksText.UNREADABLE.contains("not listed"))
        val body = ShareLinksText.START_OVER_BODY
        assertTrue(body, body.contains("no longer be listed here") && body.contains("keep working until they end"))
        assertEquals("Start a new list", ShareLinksText.START_OVER)
        val page = source("ui/backup/ShareLinksPage.kt")
        // The control shows only for the list that cannot be read, and asks first.
        val unreadable = page.substring(page.indexOf("if (s.unreadable) {"), page.indexOf("} else if (s.records.isEmpty())"))
        assertTrue(unreadable.contains("Note(ShareLinksText.UNREADABLE)") && unreadable.contains("onClick = { startingOver = true }"))
        assertTrue(page.contains("Ask(ShareLinksText.START_OVER_TITLE, ShareLinksText.START_OVER_BODY, ShareLinksText.START_OVER, onConfirm = model::startOver"))
    }

    @Test
    fun theWordsKeepTheProductRules() {
        val words = listOf(
            ShareLinksText.ROW_SUMMARY, ShareLinksText.EMPTY, ShareLinksText.UNREADABLE, ShareLinksText.UNUSABLE, ShareLinksText.NO_KEYS, ShareLinksText.SITE_NONE, ShareLinksText.SITE_INTRO,
            ShareLinksText.ADDRESS_BAD, ShareLinksText.TOKEN_HINT, ShareLinksText.TOKEN_BAD, ShareLinksText.TOKEN_KEPT, ShareLinksText.TOKEN_REMOVED,
            ShareLinksText.CANCEL_ONE_BODY, ShareLinksText.consentBody("h.example"), ShareLinksText.cancelAllQuestion(3), ShareLinksText.stopUsingLine(2),
            ShareLinksText.stopUsingLine(null), ShareLinksText.siteSummary(ready), ShareLinksText.siteSummary(ready.copy(serviceReady = false)), ShareLinksText.siteSummary(null),
            ShareLinksText.serviceRowSummary(true), ShareLinksText.serviceRowSummary(false),
            ShareLinksText.CANCELLED, ShareLinksText.CANCELLED_ALL, ShareLinksText.LIST_NOT_UPDATED, ShareLinksText.STOPPED, ShareLinksText.NOT_DONE, ShareLinksText.FORWARD, ShareLinksText.AFTER_STOP,
            ShareLinksText.START_OVER_BODY, ShareLinksText.STARTED_OVER,
        ) + ServiceWhy.entries.map(ShareLinksText::tested)
        // The empty list is one calm sentence.
        assertEquals(1, Regex("""\. |\.$""").findAll(ShareLinksText.EMPTY).count())
        val american = Regex("""(?i)\b(canceled|canceling|color|recognize|organize|license)\b""")
        val people = Regex("""(?i)\b(face|faces|recogni[sz]e|recogni[sz]ing|person)\b""")
        for (w in words) {
            assertFalse(w, '—' in w || '–' in w)
            assertFalse(w, american.containsMatchIn(w))
            assertFalse(w, people.containsMatchIn(w))
            assertFalse(w, "Nothing " in w && !w.startsWith("Nothing is sent") && "Nothing is sent" !in w)
        }
    }

    // ------------------------------------------------------------------------------------------------------------- wiring

    private fun source(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun theBackUpPageOpensShareLinksBesideTheLibraryAndStopUsingCountsTheLinksFirst() {
        val page = source("ui/backup/BackupEntry.kt")
        assertTrue(page.contains("ShareLinksPage(onClose = { links = false })"))
        // The row is one of the library's rows, so it shows only with the bucket's key on the phone.
        val libraryRows = page.substring(page.indexOf("if (libraryRow) {"), page.indexOf("item(key = \"cloud-allow\")"))
        assertTrue(libraryRows.contains("item(key = \"cloud-links\")") && libraryRows.contains("onClick = onOpenLinks"))
        assertTrue(page.contains("private const val LIBRARY_ROWS = 3"))
        // Stop using reads the count off the main thread before its question opens, and the question starts with it.
        assertTrue(page.contains("forgetLinks = ShareLinksText.stopUsingLine(withContext(Dispatchers.IO) { ShareStores.liveLinks(context) })"))
        assertTrue(page.contains("if (isCloud) forgetLinks + CloudText.forgetDialog("))
    }

    @Test
    fun theLinksPageCopiesTheStoredLinkAndOffersCancelOnlyByTheRule() {
        val page = source("ui/backup/ShareLinksPage.kt")
        assertTrue(page.contains("onCopy = { ShareClip.copy(context, r.link) }"))
        assertTrue(page.contains("if (ShareLinksText.canCancel(r, site, now)) TextButton(onClick = onCancel"))
        assertTrue(page.contains("item(key = \"empty\") { Note(ShareLinksText.EMPTY) }"))
        // Each of a row's three buttons is at least 48 dp tall.
        val row = page.substring(page.indexOf("private fun LinkRow("), page.indexOf("private fun Ask("))
        assertEquals(3, row.split("TextButton(onClick = on").size - 1)
        assertEquals(3, Regex("""TextButton\(onClick = on\w+,[^\n]*modifier = tall""").findAll(row).count())
    }

    @Test
    fun theSitePageIsASecureWindowAndKeepsTheTokenOutOfSavedState() {
        val page = source("ui/backup/ShareSitePage.kt")
        assertTrue(page.contains("VaultSecureWindow()"))
        assertTrue(page.contains("var token by remember { mutableStateOf(\"\") }"))
        assertFalse(Regex("""token by rememberSaveable""").containsMatchIn(page))
        assertTrue(page.contains("ShareLinksText.consentBody(host)"))
    }
}
