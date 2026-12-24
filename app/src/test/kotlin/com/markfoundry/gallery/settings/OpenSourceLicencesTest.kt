package com.markfoundry.gallery.settings

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSourceLicencesTest {
    @Test
    fun everyLibraryTheAppShipsIsListedInAbout() {
        // Only `implementation` lines ship; test-only libraries are not in the app.
        val groups = Regex("""^\s*implementation\((?:platform\()?"([^":]+):""", RegexOption.MULTILINE)
            .findAll(File("build.gradle.kts").readText())
            .map { it.groupValues[1] }
            .toSet()
        assertTrue(groups.isNotEmpty())
        val missing = groups.filterNot(OpenSourceLicences::covers)
        assertTrue("add these to OpenSourceLicences: $missing", missing.isEmpty())
        // Only licences the project allows (Apache-2.0, MIT, BSD).
        assertTrue(OpenSourceLicences.all.all { it.licence.startsWith("Apache") || it.licence.startsWith("MIT") || it.licence.startsWith("BSD") })
    }
}
