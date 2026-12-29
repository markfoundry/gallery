package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.AppInfo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The privacy policy row of Settings > About: reads one constant, is hidden while it is blank, opens in the browser. The address is
 * the one the Play Console is given (docs/play); `NetworkOnlyInNetTest` lets this file hold it because the user leaves the app.
 */
class PrivacyLinksTest {
    private val source = File("src/main/kotlin/com/markfoundry/gallery/ui/settings/PrivacyLinks.kt").readText()
    private val about = File("src/main/kotlin/com/markfoundry/gallery/ui/settings/AboutPage.kt").readText()

    @Test
    fun theAddressIsBlankOrAPlainHttpsPage() {
        val url = PrivacyLinks.POLICY_URL
        if (url.isEmpty()) return
        assertTrue("https only: $url", url.startsWith("https://"))
        assertFalse("no query, fragment or credentials in the address", url.contains('?') || url.contains('#') || url.contains('@'))
        assertFalse("no spaces", url.any { it.isWhitespace() })
        assertTrue("a host and a path: $url", url.removePrefix("https://").contains('.'))
    }

    @Test
    fun theRowIsHiddenWhileTheAddressIsBlank() {
        assertEquals(PrivacyLinks.POLICY_URL.isNotBlank(), PrivacyLinks.shown)
        assertTrue("the About card draws the row only when shown", about.contains("if (PrivacyLinks.shown)"))
    }

    @Test
    fun theFileHoldsOnlyThatAddressAndOnlyHandsItToTheBrowser() {
        val addresses = Regex("""https?://[^\s"')]+""").findAll(source.lines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") || it.trimStart().startsWith("/*") }.joinToString("\n")).toList()
        assertTrue("at most the one constant: $addresses", addresses.size <= 1)
        assertTrue(source.contains("Intent.ACTION_VIEW"))
        for (forbidden in listOf("java.net", "HttpURLConnection", "openConnection", "openStream", "WebView")) assertFalse(forbidden, source.contains(forbidden))
    }

    @Test
    fun theLicenceLinePromisesNothingThePlayAgreementOverrides() {
        // Play's agreement gives its users the right to use the app and wins over a conflicting end-user licence (docs/play/LEGAL.md 5.3):
        // the About text says the app is free to use and puts PolyForm Strict on the source code only.
        assertEquals(
            "${AppInfo.NAME} is free to use. Its source code is under the PolyForm Strict License 1.0.0: source available, not open source. " +
                "Others may read the code but may not copy it or make changed versions. " +
                "The libraries and models the app uses keep their own licences, listed under Licences.",
            AboutText.LICENCE,
        )
        for (forbidden in listOf("noncommercial", "non-commercial", "personal", "not allowed", "Sharing copies")) assertFalse(forbidden, AboutText.LICENCE.contains(forbidden, ignoreCase = true))
        assertEquals("Copyright (c) 2026 markfoundry", AboutText.COPYRIGHT)
    }

    @Test
    fun aboutNoLongerClaimsToHaveNoLinks() {
        // The text of docs/play/LEGAL.md 5.3 as updated for the cloud backup, while the policy row is hidden; "No web links" goes when a link row exists.
        assertEquals("No web links, no update checks, no account. The only connections ${AppInfo.NAME} makes are a model download you allowed and, only if you set them up and allow them, a cloud backup to a bucket of your own and a share service of your own.", AboutText.network(false))
        assertFalse(AboutText.network(true), AboutText.network(true).contains("links,"))
        assertEquals("No update checks, no account. The only connections ${AppInfo.NAME} makes are a model download you allowed and, only if you set them up and allow them, a cloud backup to a bucket of your own and a share service of your own.", AboutText.network(true))
        assertTrue(AboutText.POLICY.startsWith("Opens in your browser"))
        assertTrue(AboutText.ON_PHONE.contains("Privacy"))
    }
}
