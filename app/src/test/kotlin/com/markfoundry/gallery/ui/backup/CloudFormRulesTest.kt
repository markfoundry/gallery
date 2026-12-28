package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.CloudField
import com.markfoundry.gallery.backup.cloud.CloudForm
import com.markfoundry.gallery.backup.cloud.CloudFormCheck
import com.markfoundry.gallery.domain.CloudProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudFormRulesTest {
    private val good = CloudForm(CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "", "my-photos", "keyid", "keytext", "")

    private fun withKey(form: CloudForm, id: String = form.keyId, key: String = form.secret) = form.copy(keyId = id, secret = key)
    private val page = SourceScan.code(SourceScan.files().first { it.first == "ui/backup/CloudSetupPage.kt" }.second)

    // ---- the endpoint is typed, never filled in ----

    @Test
    fun aProviderTabNeverWritesAnExampleHostIntoTheEndpoint() {
        for (from in CloudProvider.entries) for (to in CloudProvider.entries) {
            val after = CloudFormRules.hostAfterSwitch("", from, to)
            assertEquals("empty stays empty ($from to $to)", "", after)
            assertFalse("no example in the field", CloudProvider.entries.any { it.exampleHost.isNotEmpty() && it.exampleHost == after })
        }
        assertTrue("the page does not copy an example host either", !page.contains("provider.exampleHost") && !page.contains("next.exampleHost"))
        assertTrue("the example is a hint of the field", page.contains("placeholder = example"))
    }

    @Test
    fun aHostThatIsOnlyAnExampleIsClearedByATabAndWhatTheUserTypedStays() {
        assertEquals("", CloudFormRules.hostAfterSwitch(CloudProvider.R2.exampleHost, CloudProvider.R2, CloudProvider.B2))
        assertEquals("", CloudFormRules.hostAfterSwitch(CloudProvider.B2.exampleHost, CloudProvider.R2, CloudProvider.S3))
        assertEquals("", CloudFormRules.hostAfterSwitch("  S3.US-WEST-004.BACKBLAZEB2.COM ", CloudProvider.B2, CloudProvider.R2))
        assertEquals("abc123.r2.cloudflarestorage.com", CloudFormRules.hostAfterSwitch("abc123.r2.cloudflarestorage.com", CloudProvider.B2, CloudProvider.R2))
        assertEquals("s3.eu-central-003.backblazeb2.com", CloudFormRules.hostAfterSwitch("s3.eu-central-003.backblazeb2.com", CloudProvider.R2, CloudProvider.B2))
    }

    @Test
    fun theSameTabAgainChangesNothingAndANoExampleProviderHasNothingToClear() {
        assertEquals(CloudProvider.B2.exampleHost, CloudFormRules.hostAfterSwitch(CloudProvider.B2.exampleHost, CloudProvider.B2, CloudProvider.B2))
        // Custom has no example host: an empty string must not match "every empty host".
        assertEquals("my.host.example", CloudFormRules.hostAfterSwitch("my.host.example", CloudProvider.CUSTOM, CloudProvider.B2))
        assertEquals("s3.example.com", CloudFormRules.exampleHost(CloudProvider.CUSTOM))
        assertEquals(CloudProvider.R2.exampleHost, CloudFormRules.exampleHost(CloudProvider.R2))
    }

    // ---- which field is looked at first ----

    @Test
    fun theFirstProblemIsTheFirstFieldFromTheTopOfTheFormNotTheFirstTheCheckFound() {
        // The engine adds a bucket problem before a key ID one, and the key ID before the folder: the order of the screen is what counts.
        val empty = CloudForm(CloudProvider.B2)
        val found = CloudFormCheck.check(empty) as CloudFormCheck.Problems
        val said = CloudFormRules.describe(empty, found)
        assertEquals(listOf(CloudField.HOST, CloudField.BUCKET, CloudField.KEY_ID, CloudField.SECRET), said.keys.toList())
        assertEquals(CloudField.HOST, CloudFormRules.firstProblem(said))
        assertEquals(CloudField.BUCKET, CloudFormRules.firstProblem(mapOf(CloudField.SECRET to "x", CloudField.PREFIX to "y", CloudField.BUCKET to "z")))
        assertEquals(CloudField.PREFIX, CloudFormRules.firstProblem(mapOf(CloudField.PREFIX to "y")))
        assertNull(CloudFormRules.firstProblem(emptyMap()))
        assertEquals(listOf(CloudField.HOST, CloudField.REGION, CloudField.BUCKET, CloudField.KEY_ID, CloudField.SECRET, CloudField.PREFIX), CloudFormRules.onScreen)
    }

    @Test
    fun testConnectionScrollsToTheFirstProblemAndFocusesIt() {
        assertTrue(page.contains("reveal = CloudFormRules.firstProblem(problems)"))
        assertTrue(page.contains("handles.getValue(field).reveal()"))
        val field = page.substring(page.indexOf("private fun Field("))
        assertTrue("a field can be scrolled to", field.contains(".bringIntoViewRequester(handles.view)"))
        assertTrue("and focused", field.contains(".focusRequester(handles.focus)"))
        assertTrue("and tells when it was left", field.contains("hadFocus && !state.isFocused"))
        // Every field of the form is wired to its own handles and its own check on leaving.
        for (f in CloudField.entries) assertTrue("$f", page.contains("handles.getValue(CloudField.$f)") && page.contains("leave(CloudField.$f)"))
    }

    // ---- when a field is called wrong ----

    @Test
    fun aFieldIsCalledWrongWhenTheUserLeavesItOnlyIfSomethingWrongIsInIt() {
        assertNull("nothing typed: not nagged on the way past", CloudFormRules.onLeaving(good.copy(host = ""), CloudField.HOST))
        assertNull(CloudFormRules.onLeaving(good.copy(bucket = ""), CloudField.BUCKET))
        assertNull(CloudFormRules.onLeaving(good.copy(keyId = "", secret = ""), CloudField.KEY_ID))
        assertNull("a good host", CloudFormRules.onLeaving(good, CloudField.HOST))
        assertEquals("Only secure (https) addresses work", CloudFormRules.onLeaving(good.copy(host = "http://s3.example.com"), CloudField.HOST))
        assertEquals("That is not a host name", CloudFormRules.onLeaving(good.copy(host = "s3"), CloudField.HOST))
        assertTrue(CloudFormRules.onLeaving(good.copy(bucket = "AB"), CloudField.BUCKET)!!.startsWith("A bucket name has 3 to 63"))
        assertTrue(CloudFormRules.onLeaving(good.copy(region = "Us West"), CloudField.REGION)!!.startsWith("A region is letters"))
    }

    @Test
    fun onlyTheFieldThatWasLeftIsCalledWrong() {
        val bad = good.copy(host = "http://x.example.com", bucket = "AB")
        assertNull("the bucket is wrong too, but the host is what was left", CloudFormRules.onLeaving(bad, CloudField.REGION))
        assertEquals("Only secure (https) addresses work", CloudFormRules.onLeaving(bad, CloudField.HOST))
    }

    @Test
    fun theKeysAreNamedInTheWordsOfTheirProviderAndAnEmptyKeyIsToldFromOneWithASpace() {
        assertEquals("Key ID", CloudText.keyIdLabel(CloudProvider.B2))
        assertEquals("Application key", CloudText.secretLabel(CloudProvider.B2))
        for (p in listOf(CloudProvider.R2, CloudProvider.S3, CloudProvider.CUSTOM)) {
            assertEquals("Access key ID", CloudText.keyIdLabel(p))
            assertEquals("Secret access key", CloudText.secretLabel(p))
        }
        val s3 = good.copy(provider = CloudProvider.S3)
        assertEquals("Type the access key ID", CloudFormRules.words(CloudProvider.S3, CloudField.KEY_ID, "", "engine"))
        assertEquals("Type the secret access key", CloudFormRules.words(CloudProvider.S3, CloudField.SECRET, "  ", "engine"))
        assertEquals("Type the key ID", CloudFormRules.words(CloudProvider.B2, CloudField.KEY_ID, "", "engine"))
        assertEquals("Type the application key", CloudFormRules.words(CloudProvider.B2, CloudField.SECRET, "", "engine"))
        assertEquals("The access key ID cannot have a space or a line break in it", CloudFormRules.onLeaving(withKey(s3, id = "ab cd"), CloudField.KEY_ID))
        assertEquals("The secret access key cannot have a space or a line break in it", CloudFormRules.onLeaving(withKey(s3, key = "ab\ncd"), CloudField.SECRET))
        // Leading and trailing spaces are trimmed by the check, so they are not a problem.
        assertNull(CloudFormRules.onLeaving(withKey(s3, id = " abcd "), CloudField.KEY_ID))
        assertEquals("engine words for everything else", "engine", CloudFormRules.words(CloudProvider.S3, CloudField.BUCKET, "x", "engine"))
    }

    @Test
    fun noMessageCarriesWhatWasTypedInAKey() {
        val firstMarker = "MarkerAlpha"
        val secondMarker = "MarkerBeta"
        val form = withKey(good, id = "$firstMarker x", key = "$secondMarker y")
        val said = CloudFormRules.describe(form, CloudFormCheck.check(form) as CloudFormCheck.Problems)
        for (message in said.values) assertTrue(message, firstMarker !in message && secondMarker !in message)
        assertEquals(setOf(CloudField.KEY_ID, CloudField.SECRET), said.keys)
    }

    @Test
    fun theRegionLineDoesNotPromiseWhatTheEndpointCannotGive() {
        assertEquals("Leave empty to take it from the endpoint (us-west-004)", CloudText.regionHint(CloudProvider.B2, "s3.us-west-004.backblazeb2.com"))
        assertEquals("Leave empty to take it from the endpoint (eu-west-2)", CloudText.regionHint(CloudProvider.S3, "s3.eu-west-2.amazonaws.com"))
        assertEquals("Leave empty for us-east-1", CloudText.regionHint(CloudProvider.CUSTOM, "s3.example.com"))
        assertEquals("Leave empty for auto", CloudText.regionHint(CloudProvider.R2, ""))
        // An endpoint that carries no region: the default is what is used, and that is what is said.
        assertEquals("AWS host without a region", "Leave empty for eu-central-1", CloudText.regionHint(CloudProvider.S3, "s3.amazonaws.com"))
        assertEquals("a Backblaze host on the AWS tab", "Leave empty for eu-central-1", CloudText.regionHint(CloudProvider.S3, "s3.us-west-004.backblazeb2.com"))
        assertEquals("nothing typed yet", "Leave empty for us-west-004", CloudText.regionHint(CloudProvider.B2, ""))
        assertEquals("another service on the Backblaze tab", "Leave empty for us-west-004", CloudText.regionHint(CloudProvider.B2, "youraccountid.r2.cloudflarestorage.com"))
        // What the hint says is what the check uses.
        for ((p, host) in listOf(CloudProvider.S3 to "s3.amazonaws.com", CloudProvider.B2 to "s3.eu-central-003.backblazeb2.com", CloudProvider.S3 to "s3.ap-south-1.amazonaws.com")) {
            assertTrue("$p $host", p.regionFor(host) in CloudText.regionHint(p, host))
        }
    }

    // ---- Test connection's lines survive a field being left (P2-1) ----

    @Test
    fun anEmptyFieldKeepsTheLineTestConnectionGaveItWhenTheCursorLeavesIt() {
        val empty = CloudForm(CloudProvider.B2)
        val found = CloudFormRules.describe(empty, CloudFormCheck.check(empty) as CloudFormCheck.Problems)
        // The cursor is in the empty Bucket field; Test connection flagged it and the field above; the focus moves to the first bad field.
        for (field in listOf(CloudField.BUCKET, CloudField.KEY_ID, CloudField.SECRET)) {
            assertEquals("$field keeps its line", found, CloudFormRules.afterLeaving(found, empty, field))
        }
        assertEquals("Type the key ID", CloudFormRules.afterLeaving(found, empty, CloudField.KEY_ID)[CloudField.KEY_ID])
    }

    @Test
    fun aFieldWithSomethingInItIsCheckedAgainWhenLeft() {
        val bad = good.copy(host = "http://s3.example.com")
        val said = mapOf(CloudField.HOST to "old words", CloudField.BUCKET to "Type something")
        // Wrong: the line is the current one.
        assertEquals("Only secure (https) addresses work", CloudFormRules.afterLeaving(said, bad, CloudField.HOST)[CloudField.HOST])
        // Fine now: the line goes, and only that one.
        assertEquals(mapOf(CloudField.BUCKET to "Type something"), CloudFormRules.afterLeaving(said, good, CloudField.HOST))
        // Nothing was said and the field is fine: nothing is said.
        assertEquals(emptyMap<CloudField, String>(), CloudFormRules.afterLeaving(emptyMap(), good, CloudField.HOST))
        assertTrue("the page leaves through the rule", page.contains("problems = CloudFormRules.afterLeaving(problems, form(), field)"))
    }

    @Test
    fun theTabThatIsAlreadyChosenChangesNothing() {
        val select = page.substring(page.indexOf("onSelect = { i ->"), page.indexOf("description = \"Provider\""))
        val early = select.indexOf("if (next == provider) return@SegmentedChoice")
        assertTrue("an early return for the same tab: $select", early > 0)
        assertTrue("before it clears the region and the problems", early < select.indexOf("region = \"\"") && early < select.indexOf("problems = emptyMap()"))
    }
}
