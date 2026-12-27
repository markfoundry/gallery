package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTextTest {
    @Test
    fun theProvidersAreTheFourOfTheBriefInShortLabels() {
        assertEquals(listOf("B2", "R2", "AWS S3", "Custom"), CloudText.providers.map(CloudText::providerLabel))
    }

    @Test
    fun theBackblazeHelpAsksForTheRightsThatDoNotDeleteAndOneBucket() {
        val help = CloudText.help(CloudProvider.B2)
        for (right in listOf("listFiles", "readFiles", "writeFiles")) assertTrue("$right is not asked for", right in help)
        assertTrue("it says not to give deleteFiles", "Do not give it deleteFiles" in help)
        assertTrue("one bucket", "for that one bucket" in help)
        assertTrue("versions", "keeps every version" in help && "hide files" in help)
        assertFalse("Backblaze help is only for Backblaze", "listFiles" in CloudText.help(CloudProvider.R2))
    }

    @Test
    fun theConsentNamesTheExactHostAndBucketAndWhatIsSentAndNotSent() {
        val body = CloudText.consentBody("s3.us-west-004.backblazeb2.com", "my-photos")
        assertTrue(body, "s3.us-west-004.backblazeb2.com" in body && "my-photos" in body)
        assertTrue(body, "encrypted on this phone before it leaves it" in body)
        assertTrue(body, "nothing is sent until you allow this" in body)
        assertTrue(body.contains(AppInfo.NAME))
    }

    @Test
    fun theCodePageTellsTheTruthAboutLosingItAndListsWhatANewPhoneNeeds() {
        assertTrue("no one else" in CloudText.CODE_INTRO && "cannot get it back" in CloudText.CODE_INTRO)
        val lines = CloudText.detailLines(CloudConfig(CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "us-west-004", "my-photos", "phone/"))
        assertEquals(listOf("Endpoint", "Region", "Bucket", "Folder"), lines.map { it.first })
        assertEquals("phone", lines.last().second)
        assertEquals("no folder, no line", listOf("Endpoint", "Region", "Bucket"), CloudText.detailLines(CloudConfig(CloudProvider.B2, "h.example.com", "r1", "bkt")).map { it.first })
    }

    @Test
    fun forgettingNamesWhatStaysAndWhatIsLost() {
        val text = CloudText.forgetDialog("my-photos on s3.example.com")
        assertTrue(text, "Nothing is deleted in the bucket or on this phone" in text)
        assertTrue(text, "Without your written copy of the code the backup cannot be opened again" in text)
        // The row that opens the dialog already says what stays in the bucket.
        assertTrue(CloudText.FORGET_SUMMARY, "What is in the bucket stays there" in CloudText.FORGET_SUMMARY)
    }

    @Test
    fun noWordIsAboutRecognisingPeople() {
        val all = listOf(
            CloudText.FORM_INTRO, CloudText.B2_HELP, CloudText.OTHER_HELP, CloudText.CODE_INTRO, CloudText.CODE_ALSO, CloudText.EXISTING_INTRO,
            CloudText.consentBody("h.example.com", "bkt"), CloudText.forgetDialog("x"), CloudText.FORGET_SUMMARY, CloudText.CHARGING_SUMMARY,
        )
        for (t in all) {
            assertFalse(t, Regex("(?i)\\\\b(face|faces|recogni[sz]e|recogni[sz]ing|people|person)\\\\b").containsMatchIn(t))
        }
    }
}
