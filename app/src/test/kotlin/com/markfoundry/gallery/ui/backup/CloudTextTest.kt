package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTextTest {
    /** Stop using under a restore that did not stop: its own words, not the full phone's. */
    /** By then the backup and a restore were stopped and the delete's work was cancelled: "nothing was changed" would be false. */
    @Test
    fun aDeleteThatDidNotStopSaysWhatWasStoppedAndWhatIsKept() {
        val said = CloudText.DELETE_DID_NOT_STOP
        assertEquals(
            "A delete from your cloud is still being applied and did not stop. The backup and any restore were stopped. " +
                "This cloud is still set up, and its key and your saved requests are kept. Try again in a moment.",
            said,
        )
        assertFalse(said.contains("Nothing was changed", ignoreCase = true))
        // The order that makes it true: the runs are stopped before the forget is tried, and a forget that was refused resets nothing.
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        val stop = page.indexOf("BackupScheduler.stopAndWait(context)")
        val forget = page.indexOf("CloudStores.forgetNow(context, cloudTarget)")
        val reset = page.indexOf("cloudState?.update { CloudConfig() }")
        assertTrue(stop in 0 until forget && forget < page.indexOf("CloudText.DELETE_DID_NOT_STOP") && page.indexOf("return@launch", forget) < reset)
    }

    @Test
    fun aRestoreThatDidNotStopIsNotCalledAFullPhone() {
        assertEquals("The restore did not stop. Try again.", CloudText.RESTORE_DID_NOT_STOP)
        assertFalse(CloudText.RESTORE_DID_NOT_STOP.contains("room"))
        assertTrue(CloudText.COULD_NOT_FORGET.contains("no room"))
    }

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
        assertTrue(body, "Nothing is sent or read until you allow this" in body)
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

    /**
     * The one switch also lets the Cloud library and a restore read the copies back, and that tells the provider which files are viewed or restored and
     * roughly which part of a video was watched: the sheet says both, and the row's words name reading too.
     */
    @Test
    fun theConsentAndItsRowSayTheSameSwitchReadsTheCopiesBackAndWhatThatShowsTheProvider() {
        val body = CloudText.consentBody("h.example.com", "bkt")
        assertTrue(body, CloudText.WHAT_READING_SHOWS in body)
        // Review of 28 Dec: the thumbnails fetched for the tiles scrolled past tell the provider which part of the library was looked at.
        for (fact in listOf("read the copies back", "which files are viewed or restored", "which thumbnails are fetched for the tiles you scroll past", "the previews of photos Free up space moved off this phone, fetched on Wi-Fi so that the Photos tab can show them", "roughly which part was watched")) {
            assertTrue("$fact: $body", fact in body)
        }
        // Share links write to the bucket under the same switch, and the sheet says what a link gives.
        assertTrue(body, CloudText.WHAT_SHARING_WRITES in body && "one more file in the cloud" in body && "the original files" in body)
        assertTrue(body, body.indexOf(CloudText.WHAT_SHARING_WRITES) < body.indexOf("Nothing is sent or read until you allow this"))
        assertFalse("a row that says only sending: ${CloudText.CONSENT_ROW_TITLE}", CloudText.CONSENT_ROW_TITLE.startsWith("Send"))
        assertEquals("Off. Nothing is sent or read.", CloudText.consentRowSummary(false))
        assertTrue(CloudText.consentRowSummary(true), "reading them back" in CloudText.consentRowSummary(true) && "sent or read" in CloudText.consentRowSummary(true))
    }

    @Test
    fun theCodePageTellsTheTruthAboutLosingItAndListsWhatANewPhoneNeeds() {
        assertTrue("no one else" in CloudText.CODE_INTRO && "cannot get it back" in CloudText.CODE_INTRO)
        val lines = CloudText.detailLines(CloudConfig(CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "us-west-004", "my-photos", "phone/"))
        assertEquals(listOf("Endpoint", "Region", "Bucket name", "Folder"), lines.map { it.first })
        assertEquals("phone", lines.last().second)
        assertEquals("the setup field carries the same label, and a line that says what it is", "Bucket name" to "The name of the storage in your provider's console", CloudText.BUCKET_FIELD to CloudText.BUCKET_FIELD_HELP)
        assertEquals("no folder, no line", listOf("Endpoint", "Region", "Bucket name"), CloudText.detailLines(CloudConfig(CloudProvider.B2, "h.example.com", "r1", "bkt")).map { it.first })
    }

    @Test
    fun forgettingNamesWhatStaysAndWhatIsLost() {
        val text = CloudText.forgetDialog("my-photos on s3.example.com")
        // A restore that has not finished loses its hidden, unfinished files: nothing ELSE is deleted on the phone, and nothing in the bucket.
        assertTrue(text, "the hidden files it had not finished writing are deleted. Nothing else is deleted on this phone, and nothing in the cloud" in text)
        assertFalse(text, "Nothing is deleted in the cloud or on this phone" in text)
        assertTrue(text, "Without your written copy of the code the backup cannot be opened again" in text)
        // Everything that is removed from the phone is named: the master key, the notes of what was copied, and the waiting index entries.
        for (word in listOf("master key", "notes of what was copied", "waiting to be added")) assertTrue("$word: $text", word in text)
        // cloudlib: Stop using also clears the library's saved list and thumbnails and forgets a restore's queue (what it put back stays); and, since the
        // saved copies (docs/CLOUD_BACKUP.md 13.9), the copies of what was opened, named before "Nothing else is deleted".
        for (word in listOf("Cloud library's saved list, thumbnails and copies of the photos and videos you opened", "A restore that has not finished stops there: what it put back stays")) {
            assertTrue("$word: $text", word in text)
        }
        assertTrue(text.indexOf("copies of the photos and videos you opened") < text.indexOf("Nothing else is deleted"))
        // Share links (sealed-bucket/spec/WEB_SHARING.md section 7): the list of links and the share site go too, named before "Nothing else is deleted".
        assertTrue(text, text.indexOf("the list of share links you made with your share site and its owner token") in 0 until text.indexOf("Nothing else is deleted"))
        assertTrue(CloudText.FORGET_SUMMARY, "its share links" in CloudText.FORGET_SUMMARY)
        // The row that opens the dialog already says what stays in the bucket.
        assertTrue(CloudText.FORGET_SUMMARY, "What is in your cloud stays there" in CloudText.FORGET_SUMMARY)
    }

    @Test
    fun theDuplicatesSwitchSaysOnlyIdenticalFilesAreSkippedInOneLine() {
        assertEquals("Skip files already backed up", CloudText.DUPLICATES_TITLE)
        val line = CloudText.DUPLICATES_SUMMARY
        assertTrue(line, "Only identical files are skipped" in line)
        assertFalse("one line", '\n' in line)
        assertFalse("no em dash", '\u2014' in line)
        assertFalse("no promise of a saving", Regex("""(?i)\b(save|saves|saving|faster|GB)\b""").containsMatchIn(line))
    }

    @Test
    fun withoutPhotoLocationsTheSwitchSaysOnceThatPhotosAreComparedWithoutTheirPlace() {
        assertEquals("with the permission, the one line", CloudText.DUPLICATES_SUMMARY, CloudText.duplicatesSummary(on = true, placesHidden = false))
        assertEquals("off, nothing more", CloudText.DUPLICATES_SUMMARY, CloudText.duplicatesSummary(on = false, placesHidden = true))
        val missing = CloudText.duplicatesSummary(on = true, placesHidden = true)
        assertEquals(listOf(CloudText.DUPLICATES_SUMMARY, CloudText.DUPLICATES_NO_LOCATIONS), missing.lines())
        assertEquals("Without Photo locations, photos are compared with their place left out, so a photo whose copy in the cloud keeps its place is uploaded again.", CloudText.DUPLICATES_NO_LOCATIONS)
        assertFalse("no em dash", '\u2014' in missing)
    }

    @Test
    fun noWordIsAboutRecognisingPeople() {
        val all = listOf(
            CloudText.FORM_INTRO, CloudText.B2_HELP, CloudText.R2_HELP, CloudText.S3_HELP, CloudText.OTHER_HELP, CloudText.CODE_INTRO, CloudText.CODE_ALSO, CloudText.EXISTING_INTRO,
            CloudText.consentBody("h.example.com", "bkt"), CloudText.forgetDialog("x"), CloudText.FORGET_SUMMARY, CloudText.CHARGING_SUMMARY,
            CloudText.DUPLICATES_TITLE, CloudText.DUPLICATES_SUMMARY, CloudText.DUPLICATES_NO_LOCATIONS,
        )
        // The pattern is a raw string: "\\\\b" in a normal string is a backslash and a b, which matched nothing and let this test pass for any text.
        val about = Regex("""(?i)\b(face|faces|recogni[sz]e|recogni[sz]ing|people|person)\b""")
        for (t in all) assertFalse(t, about.containsMatchIn(t))
    }

    @Test
    fun theWordsAboutPeopleCheckCatchesABadSample() {
        val about = Regex("""(?i)\b(face|faces|recogni[sz]e|recogni[sz]ing|people|person)\b""")
        for (bad in listOf("Photos can recognise people", "Find a face", "Which Person is this", "It is recognizing faces")) assertTrue(bad, about.containsMatchIn(bad))
        // Whole words only: "surface" and "interface" are not about faces.
        for (fine in listOf("A surface", "An interface", "Encrypted on this phone")) assertFalse(fine, about.containsMatchIn(fine))
    }

    @Test
    fun theBackblazeHelpIsShortParagraphsWithTheCommandOnALineOfItsOwn() {
        val parts = CloudText.helpParts(CloudProvider.B2)
        assertEquals("the paragraphs read as the one help text", CloudText.help(CloudProvider.B2), parts.joinToString("\n") { it.text })
        assertTrue("five short paragraphs, none a wall of text: ${parts.map { it.text.length }}", parts.size == 5 && parts.all { it.text.length <= 230 })
        val command = parts.filter { it.mono }
        assertEquals("exactly one monospace line, the command alone", listOf(CloudText.B2_COMMAND), command.map { it.text })
        assertFalse("the command is not inside a sentence", parts.filter { !it.mono }.any { "b2 key create" in it.text })
        assertTrue("and it is the line after the sentence that introduces it", parts[parts.indexOf(command.single()) - 1].text.endsWith("command line:"))
    }

    @Test
    fun eachProviderTabSaysSomethingOfItsOwnAndOnlyWhatItCanGive() {
        val r2 = CloudText.help(CloudProvider.R2)
        val s3 = CloudText.help(CloudProvider.S3)
        val other = CloudText.help(CloudProvider.CUSTOM)
        assertEquals(4, setOf(CloudText.help(CloudProvider.B2), r2, s3, other).size)
        assertTrue(r2, ".r2.cloudflarestorage.com" in r2 && "region is auto" in r2 && "Object Read and Write" in r2)
        assertTrue("an EU jurisdiction bucket has its own host: $r2", ".eu.r2.cloudflarestorage.com" in r2 && "EU jurisdiction" in r2)
        assertTrue("it says that token can delete, as the Backblaze help does: $r2", "can also delete" in r2)
        assertTrue(s3, "amazonaws.com" in s3 && "not delete" in s3)
        assertFalse("R2 and AWS do not repeat the Backblaze advice: $r2 $s3", "Backblaze" in r2 || "Backblaze" in s3 || "listFiles" in r2 + s3)
        assertTrue("the keys are named as these providers name them", "secret access key" in r2 && "secret access key" in s3)
        // Only the secret is shown once: the access key ID stays listed at AWS and R2, and the key ID at Backblaze.
        for (t in listOf(r2, s3)) assertFalse("the access key ID is not said to be one-time: $t", "access key ID" in t)
        assertTrue(r2, "The secret access key is shown only once" in r2 && "The secret access key is shown only once" in s3)
        val b2 = CloudText.help(CloudProvider.B2)
        assertTrue(b2, "The application key is shown only once: copy it here, with the key ID" in b2 && "key ID and the application key are shown only once" !in b2)
        assertTrue(other, "S3 standard" in other)
        for (p in CloudProvider.entries) assertFalse("${p.name}: no em dash", '\u2014' in CloudText.help(p))
    }

    @Test
    fun theSetupPagesStopUsingSaysWhatIsLostAndThatLinksKeepWorking() {
        for (body in listOf(CloudText.STOP_USING_KEY_BODY, CloudText.STOP_USING_KEY_BODY_ANOTHER)) {
            assertTrue(body, "links you made keep working until they end" in body && "can no longer cancel links" in body)
            assertTrue(body, "only with the recovery code you wrote down" in body)
        }
    }

    /** The setup refuses a key file that does not open: the words for a key that cannot be used never send the user straight to it. */
    @Test
    fun aSavedKeyThatCannotBeUsedSaysTryAgainThenStopUsingThenSetUp() {
        val why = com.markfoundry.sealedbucket.backup.cloud.CloudWhy.NO_SECRETS
        val body = com.markfoundry.gallery.backup.BackupMessages.cloud(why, com.markfoundry.sealedbucket.backup.BackupResult(com.markfoundry.sealedbucket.backup.BackupEnd.Cloud(why), 0, 0, 0, 0L, 0)).body
        val at = listOf("try again", "restart the phone", "use Stop using", "set up this cloud again").map { body.indexOf(it) }
        assertTrue("$at: $body", at.all { it >= 0 } && at == at.sorted())
    }
}
