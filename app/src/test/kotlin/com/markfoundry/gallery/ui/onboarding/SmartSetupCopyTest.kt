package com.markfoundry.gallery.ui.onboarding

import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelFile
import com.markfoundry.gallery.ui.models.Connection
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartSetupCopyTest {
    private fun model(id: String, bytes: Long, host: String) = CatalogModel(
        id = id, title = id, purpose = "", licenceFile = "l", licenceName = "L", dir = "models/$id",
        files = listOf(ModelFile("f.bin", bytes, "0".repeat(64), "https://$host/f.bin")),
        requiredFor = emptyList(),
    )

    @Test
    fun theStepSaysWhatItDoesInTheMocksWords() {
        assertEquals("One download for the smart features", SmartSetupCopy.HEADLINE)
        assertEquals(listOf("Search by what is in a photo", "Live Text from photos", "Lift a subject"), SmartSetupCopy.LINES)
        assertEquals("About 175 MB", SmartSetupCopy.size(locale = Locale.US))
        assertEquals("On Wi-Fi, in the background. Keep using the app.", SmartSetupCopy.how(mobileAllowed = false))
        assertEquals("From huggingface.co and github.com, and the download servers they hand the files to.", SmartSetupCopy.sources())
        assertEquals("No photo or data is ever sent.", SmartSetupCopy.SENT)
        assertEquals("Download on Wi-Fi", SmartSetupCopy.downloadLabel(mobileAllowed = false))
        assertEquals("Not now", SmartSetupCopy.NOT_NOW)
        assertEquals("Details", SmartSetupCopy.DETAILS)
        assertEquals("Change this any time in Settings > Privacy > Downloaded models.", SmartSetupCopy.CHANGE)
    }

    @Test
    fun theSizeAndTheSourcesComeFromTheCatalogue() {
        val a = model("a", 40_000_000, "alpha.example")
        val b = model("b", 60_000_000, "beta.example")
        assertEquals("About 100 MB", SmartSetupCopy.size(listOf(a, b), Locale.US))
        assertEquals("From alpha.example and beta.example, and the download servers they hand the files to.", SmartSetupCopy.sources(listOf(a, b)))
        assertEquals("About 100 MB. On Wi-Fi, in the background. Keep using the app.", SmartSetupCopy.sizeAndHow(false, listOf(a, b), Locale.US))
        // The real catalogue's number is the sum of its three models, whatever it is.
        val total = ModelCatalog.all.sumOf { it.totalBytes }
        assertTrue(SmartSetupCopy.size(locale = Locale.US).startsWith("About "))
        assertTrue(total > 0)
    }

    @Test
    fun theSourcesNeverNameTheHostsAloneAsIfTheyWereTheOnlyServers() {
        // Review 25 Dec: the files are handed on to download servers (hf.co, githubusercontent.com): the card says so, and Details names them.
        assertTrue(SmartSetupCopy.sources().contains("download servers"))
        val details = SmartDetails.lines(ModelCatalog.CUTOUT, Locale.US).joinToString(" ")
        assertTrue(details, details.contains("githubusercontent.com"))
        val clip = SmartDetails.lines(ModelCatalog.CLIP, Locale.US).joinToString(" ")
        assertTrue(clip, clip.contains("hf.co"))
    }

    @Test
    fun detailsListTheSmallestModelFirstWithEveryFileItsSizeAndFingerprint() {
        assertEquals(listOf(ModelCatalog.CUTOUT, ModelCatalog.OCR, ModelCatalog.CLIP), SmartDetails.ordered(ModelCatalog.all.reversed()))
        for (m in ModelCatalog.all) {
            val lines = SmartDetails.lines(m, Locale.US)
            assertEquals(m.files.size + 1, lines.size)
            for (f in m.files) assertTrue(f.name, lines.any { it.startsWith(f.name) && it.contains("SHA-256 ${f.sha256Prefix}") && it.contains("bytes") })
            assertTrue(lines.last().startsWith("Source: "))
        }
    }

    @Test
    fun theWordsFollowTheMobileDataChoice() {
        assertEquals("Download", SmartSetupCopy.downloadLabel(mobileAllowed = true))
        assertEquals("On Wi-Fi or mobile data, in the background. Keep using the app.", SmartSetupCopy.how(mobileAllowed = true))
        assertFalse(SmartSetupCopy.sizeAndHow(true).contains("on Wi-Fi,"))
    }

    @Test
    fun theHelperTellsWhatTheDownloadWillWaitFor() {
        assertEquals(emptyList<String>(), SmartSetupCopy.helpers(Connection.WIFI, batteryLow = false, mobileAllowed = false))
        assertEquals(listOf(SmartSetupCopy.ON_MOBILE), SmartSetupCopy.helpers(Connection.MOBILE, batteryLow = false, mobileAllowed = false))
        assertEquals(listOf(SmartSetupCopy.LOW_BATTERY), SmartSetupCopy.helpers(Connection.WIFI, batteryLow = true, mobileAllowed = false))
        assertEquals(
            listOf(SmartSetupCopy.ON_MOBILE, SmartSetupCopy.LOW_BATTERY),
            SmartSetupCopy.helpers(Connection.MOBILE, batteryLow = true, mobileAllowed = false),
        )
        assertEquals("allowed on mobile data: nothing waits for Wi-Fi", emptyList<String>(), SmartSetupCopy.helpers(Connection.MOBILE, false, mobileAllowed = true))
        assertEquals("offline now: it starts when a network comes", emptyList<String>(), SmartSetupCopy.helpers(Connection.NONE, false, false))
        assertEquals("You are on mobile data. The download waits for Wi-Fi.", SmartSetupCopy.ON_MOBILE)
        assertEquals("The battery is low. The download waits until the phone has some charge.", SmartSetupCopy.LOW_BATTERY)
    }

    @Test
    fun theWordsMakeNoPromiseThePhoneDoesNotKeep() {
        val all = SmartSetupCopy.LINES + listOf(
            SmartSetupCopy.HEADLINE, SmartSetupCopy.HOW_WIFI, SmartSetupCopy.HOW_ANY_NETWORK, SmartSetupCopy.SENT, SmartSetupCopy.DOWNLOAD_WIFI,
            SmartSetupCopy.DOWNLOAD, SmartSetupCopy.NOT_NOW, SmartSetupCopy.DETAILS, SmartSetupCopy.CHANGE, SmartSetupCopy.ON_MOBILE,
            SmartSetupCopy.LOW_BATTERY, SmartSetupCopy.DETAILS_TITLE, SmartSetupCopy.DETAILS_CLOSE, SmartSetupCopy.size(locale = Locale.US),
            SmartSetupCopy.sources(),
        )
        for (s in all) {
            assertFalse(s, s.contains('!'))
            assertFalse("the brand name never appears in code: $s", s.contains("Nothing"))
            // PeopleOptInTest: nothing here is about recognising people.
            for (word in listOf("recognis", "recogniz", "who is")) assertFalse("$s: $word", s.contains(word, ignoreCase = true))
            assertFalse("$s: faces", Regex("""\bfaces?\b""", RegexOption.IGNORE_CASE).containsMatchIn(s))
        }
    }

    @Test
    fun theFirstWelcomeFactStillTellsTheTruthAboutTheNetwork() {
        // "goes online to download model files you agree to": the step is that agreement. The cloud backup the user sets up is named too.
        val body = OnboardingCopy.FACTS.first().body
        assertTrue(body, body.contains("to download model files you agree to"))
        assertTrue(body, body.contains("a bucket you set up yourself"))
        assertTrue(body, body.endsWith("Nothing else."))
    }
}
