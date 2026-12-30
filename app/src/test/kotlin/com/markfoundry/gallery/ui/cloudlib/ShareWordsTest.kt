package com.markfoundry.gallery.ui.cloudlib

import android.content.ClipDescription
import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.share.ShareExpiry
import com.markfoundry.sealedbucket.backup.cloud.share.ShareFailed
import com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest
import com.markfoundry.sealedbucket.backup.cloud.share.ShareTier
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The share sheet's words (sealed-bucket/spec/WEB_SHARING.md section 7, read line by line): the exact end in the phone's time zone, the sentence of what a holder gets
 * word for word as the design has it, what a tier 1 link shows its holder, the plain failures, and the clipboard's sensitive mark. Compose does not run on
 * the JVM: the wiring is read from the source.
 */
class ShareWordsTest {
    private val uk = Locale.UK
    private val london = ZoneId.of("Europe/London")
    private val now = Instant.parse("2026-12-29T09:00:00Z").toEpochMilli()

    private fun source(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun theEndLineIsTheExactMomentInThePhonesTimeZoneWithTheYearWhenItIsNotThisOne() {
        val end = Instant.parse("2026-12-31T10:30:00Z").toEpochMilli()
        assertEquals("Stops working on Thu 31 Dec at 10:30", ShareWords.endLine(end, now, london, uk))
        assertEquals("the phone's own zone", "Stops working on Thu 31 Dec at 16:00", ShareWords.endLine(end, now, ZoneId.of("Asia/Kolkata"), uk))
        assertEquals("Stops working on Fri 31 Dec 2027 at 10:30", ShareWords.endLine(Instant.parse("2027-12-31T10:30:00Z").toEpochMilli(), now, london, uk))
        assertEquals("Works until you cancel it.", ShareWords.endLine(0, now, london, uk))
    }

    @Test
    fun theSheetSaysWhatTheDesignSaysAHolderGetsWordForWord() {
        val design = File("../sealed-bucket/spec/WEB_SHARING.md").readText().replace(Regex("""\s+"""), " ")
        assertTrue("section 7's line", design.contains("\"${ShareWords.WHO_GETS}\""))
        assertTrue(ShareWords.WHO_GETS.contains("the place it was taken"))
        // Sections 3 and 4: anyone with the whole link can open and forward it; a tier 1 address shows the bucket, folder and key ID, and cannot be cancelled.
        assertTrue(ShareWords.FORWARD.contains("Anyone who has the whole link") && ShareWords.FORWARD.contains("send the link on"))
        for (fact in listOf("cannot be cancelled early", "bucket's address and name", "its folder", "key ID", "never the application key")) assertTrue(fact, ShareWords.TIER_ONE.contains(fact))
        // Both are said under the choices and again with the link.
        val sheet = source("ui/cloudlib/ShareSheet.kt")
        assertEquals(2, Regex("""Text\(ShareWords\.WHO_GETS""").findAll(sheet).count())
        assertEquals(2, Regex("""Text\(ShareWords\.FORWARD""").findAll(sheet).count())
        assertEquals(2, Regex("""if \(s\.tier == ShareTier\.PRESIGNED\) ShareWords\.TIER_ONE else ShareWords\.TIER_TWO""").findAll(sheet).count())
        // The offer of a tier 1 link after a failed registration says what such a link shows, before the tap that makes it.
        assertTrue(sheet.substring(sheet.indexOf("is SheetStep.Offer ->")).substringBefore("Buttons(").contains("Text(ShareWords.TIER_ONE"))
    }

    @Test
    fun failuresArePlainAndTheBucketThatCannotBeReachedIsSaidAsTheDesignSaysIt() {
        assertTrue(ShareWords.failed(ShareFailed(OpenWhy.UNREACHABLE)).startsWith("The bucket could not be reached."))
        assertEquals("2 of these items are not in the bucket any more. Try again to share the others without them.", ShareWords.failed(ShareFailed(OpenWhy.MISSING, missing = listOf("a", "b"))))
        assertEquals("1 of these items does not pass its check in the bucket. Try again to share the others without it.", ShareWords.failed(ShareFailed(OpenWhy.DAMAGED, damaged = listOf("a"))))
        assertEquals("Stopped. No link was made.", ShareWords.failed(ShareFailed(OpenWhy.CLOSED)))
        for (why in OpenWhy.entries) assertTrue(why.name, ShareWords.failed(ShareFailed(why)).endsWith("."))
        assertEquals("3 photos, 1 video", ShareWords.kinds(3, 1))
        assertEquals("1 photo", ShareWords.kinds(1, 0))
        assertEquals("2 videos", ShareWords.kinds(0, 2))
    }

    @Test
    fun theSheetsInputsShowTheBoundsTheCreatorChecks() {
        // The title holds at most the manifest's longest, counted as the creator counts it, and never ends in half a character.
        assertEquals(200, ShareManifest.MAX_TITLE)
        assertEquals(ShareManifest.MAX_TITLE, ShareSheetModel.fitTitle("a".repeat(300)).length)
        val smile = "\uD83D\uDE00"
        assertEquals("a".repeat(199), ShareSheetModel.fitTitle("a".repeat(199) + smile))
        assertEquals("a".repeat(198) + smile, ShareSheetModel.fitTitle("a".repeat(198) + smile + "b"))
        assertEquals("Shown at the top of the page the link opens. 12 of 200 characters.", ShareWords.titleHint(12))
        // The custom time's shortest (a whole hour) is one both tiers allow; its longest is the tier's.
        for (tier in ShareTier.entries) assertTrue(tier.name, CustomUnit.entries.minOf { it.minutes } >= ShareExpiry.minMinutes(tier))
        assertEquals("From 1 hour to 7 days.", ShareWords.customBounds(ShareTier.PRESIGNED))
        assertEquals("From 1 hour to 365 days.", ShareWords.customBounds(ShareTier.SERVICE))
        val sheet = source("ui/cloudlib/ShareSheet.kt")
        assertTrue(sheet.contains("onValueChange = { v -> model.edit { it.copy(title = ShareSheetModel.fitTitle(v)) } }"))
        assertTrue(sheet.contains("supportingText = { Text(ShareWords.titleHint(form.title.length)) }"))
        assertTrue(sheet.contains("supportingText = { Text(ShareWords.customBounds(s.tier)) }"))
    }

    @Test
    fun theWordsAreUkEnglishWithNoDashesAndSayNothingAboutRecognisingAnyone() {
        val text = source("ui/cloudlib/ShareWords.kt")
        for (bad in listOf("—", "–", "recogni", "identif", "canceled", "color", "Nothing ")) assertFalse(bad, text.contains(bad))
    }

    @Test
    fun theCopiedLinkIsMarkedSensitiveOnEveryVersionTheAppRunsOn() {
        assertEquals(ClipDescription.EXTRA_IS_SENSITIVE, ShareClip.sensitiveKey(33))
        assertEquals("the compat name before Android 13", ShareClip.COMPAT_SENSITIVE, ShareClip.sensitiveKey(30))
        assertEquals("android.content.extra.IS_SENSITIVE", ShareClip.COMPAT_SENSITIVE)
        val sheet = source("ui/cloudlib/ShareSheet.kt")
        assertTrue(sheet.contains("clip.description.extras = PersistableBundle().apply { putBoolean(sensitiveKey(), true) }"))
        // Share hands the text to Android's own sheet: no connection of the app's.
        assertTrue(sheet.contains("Intent(Intent.ACTION_SEND).setType(\"text/plain\").putExtra(Intent.EXTRA_TEXT, text)"))
        assertTrue("the sheet with the link is a secure window", sheet.contains("ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)"))
    }

    @Test
    fun shareLinkIsOfferedForItemsInTheBucketOnlyAndNeverForACoveredPage() {
        val library = source("ui/cloudlib/CloudLibraryScreen.kt")
        assertTrue(library.contains("ToolbarAction(ShareWords.TITLE, Icons.Outlined.Link, { sharingIds = tiles.restorable(selection.ids) }, enabled = page.selectEnabled && count > 0)"))
        val viewer = source("ui/cloudlib/CloudViewer.kt")
        assertTrue(viewer.contains("ToolbarAction(ShareWords.TITLE, Icons.Outlined.Link, { sharingId = id }, enabled = !currentLost && !currentCovered)"))
        val routes = source("ui/cloudlib/CloudRoutes.kt")
        assertEquals("both screens of a visit get the phone's parts", 2, Regex("""phoneShareParts\(context, visit\.library\)""").findAll(routes).count())
        assertTrue("private is the viewer's rule", source("ui/cloudlib/ShareSheet.kt").contains("e.privateFolder || folders.flow.value.isMarked(e.folder)"))
    }
}
