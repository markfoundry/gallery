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
    fun theBackblazeHelpSaysWhatTheWebsiteReallyOffersAndWhereANoDeleteKeyComesFrom() {
        val help = CloudText.help(CloudProvider.B2)
        // The website's key form has three kinds only; none of them is "list, read and write".
        assertTrue("the three kinds of the website: $help", "Read and Write, Read Only and Write Only" in help)
        assertTrue("the one to choose, and for one bucket", "choose Read and Write and restrict it to that one bucket" in help)
        assertTrue("it says that key can delete", "can also delete" in help)
        assertTrue("a key that cannot delete is made on the command line", "needs the B2 command line" in help)
        assertTrue("with the shape of the command and the three rights", "b2 key create --bucket <bucket> <name> listFiles,readFiles,writeFiles" in help)
        assertFalse("no instruction the form cannot follow", "Do not give it deleteFiles" in help)
        assertTrue("versions", "keeps every version" in help && "hide files" in help)
        assertFalse("Backblaze help is only for Backblaze", "listFiles" in CloudText.help(CloudProvider.R2))
    }

    @Test
    fun theRefusalsToLeaveABucketWithoutStopUsingAllSayWhatIsAtStakeInTheSameWords() {
        val risk = "only the recovery code you wrote down can open the old backup"
        assertTrue(CloudText.STOP_USING_FIRST, "Stop using first" in CloudText.STOP_USING_FIRST && "removes the key and the recovery code from this phone" in CloudText.STOP_USING_FIRST && risk in CloudText.STOP_USING_FIRST)
        val setup = com.markfoundry.gallery.backup.cloud.CloudSetupFlow.REPLACES_ANOTHER_BUCKET
        assertTrue(setup.body, "Stop using first" in setup.body && "key and recovery code from this phone" in setup.body && risk in setup.body)
    }

    @Test
    fun theConsentNamesTheExactHostAndBucketAndWhatIsSentAndNotSent() {
        val body = CloudText.consentBody("s3.us-west-004.backblazeb2.com", "my-photos")
        assertTrue(body, "s3.us-west-004.backblazeb2.com" in body && "my-photos" in body)
        assertTrue(body, "encrypted on this phone before it leaves it" in body)
        assertTrue(body, "Nothing is sent until you allow this" in body)
        assertTrue("the key ID goes with every request, and the sheet says so: $body", "your key ID in each request's signature" in body)
        assertTrue("the size and the time of each copy go with it: $body", "how big each copy is and when it arrives" in body)
        assertFalse("not 'nothing else': the signature and the sizes are sent: $body", "Nothing else is sent" in body)
        assertTrue(body.contains(AppInfo.NAME))
    }

    @Test
    fun theConsentAndThePageSayTheProviderSeesTheFolderNameInEveryRequestAndNobodyPromisesNoMobileData() {
        val body = CloudText.consentBody("h.example.com", "bkt")
        val said = CloudText.WHAT_GOES_WITH_THEM
        assertTrue(body, said in body)
        assertTrue(
            "one statement: what goes with the copies includes the folder name, the provider sees it, the network does not, and nothing says the connection is open: $said",
            "address of every request" in said && "your provider sees" in said && "network on the way does not see the folder name" in said && "does not encrypt it" in said &&
                "in clear" !in said && "not encrypted" !in said,
        )
        assertFalse("the statement is not split in two, the first of which says 'only': $body", Regex("""(?i)\bonly (what|your key)""").containsMatchIn(body))
        assertEquals("said once in the sheet", 1, Regex("address of every request").findAll(body).count())
        // The page's own privacy line is a composable: the line is pinned by reading the source.
        val entry = com.markfoundry.gallery.SourceScan.code(com.markfoundry.gallery.SourceScan.files().first { it.first == "ui/backup/BackupEntry.kt" }.second)
        assertTrue("the page's privacy line says the same words", entry.contains("\${CloudText.WHAT_GOES_WITH_THEM}"))
        assertFalse("and not a second, shorter one", entry.contains("Only your key ID"))
        // A mobile plan the phone counts as unmetered meets the rule: no word of the rows promises 'never mobile data'.
        assertTrue(CloudText.CHARGING_SUMMARY, "unmetered network" in CloudText.CHARGING_SUMMARY && "mobile data" !in CloudText.CHARGING_SUMMARY)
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
        // Everything that is removed from the phone is named: the master key, the notes of what was copied, and the waiting index entries.
        for (word in listOf("master key", "notes of what was copied", "waiting to be added")) assertTrue("$word: $text", word in text)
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
