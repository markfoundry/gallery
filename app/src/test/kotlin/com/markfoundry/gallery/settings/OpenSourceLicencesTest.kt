package com.markfoundry.gallery.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSourceLicencesTest {
    @Test
    fun everyLibraryTheAppShipsIsListedInAbout() {
        // Only `implementation` lines ship; test-only libraries are not in the app. The cloud package (com.markfoundry.sealedbucket, built
        // from sealed-bucket/) is the publisher's own code under the app's licence, not a third party's.
        val own = "com.markfoundry.sealedbucket"
        val all = Regex("""^\s*implementation\((?:platform\()?"([^":]+):""", RegexOption.MULTILINE)
            .findAll(File("build.gradle.kts").readText())
            .map { it.groupValues[1] }
            .toSet()
        assertTrue("the package is named by its coordinates", own in all)
        val groups = all - own
        assertTrue(groups.isNotEmpty())
        val missing = groups.filterNot(OpenSourceLicences::covers)
        assertTrue("add these to OpenSourceLicences: $missing", missing.isEmpty())
    }

    @Test
    fun everyGroupOnTheReleaseClasspathIsListed() {
        // What `./gradlew --offline :app:dependencies --configuration releaseRuntimeClasspath` resolved on 25 Dec
        // (transitive libraries included). Refresh this file when a dependency changes.
        val shipped = javaClass.classLoader!!.getResource("shipped-dependency-groups.txt")!!.readText().lines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
        assertTrue(shipped.size > 40)
        val missing = shipped.filterNot(OpenSourceLicences::covers)
        assertTrue("add these to OpenSourceLicences: $missing", missing.isEmpty())
    }

    @Test
    fun eachLicenceHasItsFullText() {
        // Only licences the project allows: Apache-2.0, MIT (and Bouncy Castle's MIT text), BSD-3-Clause.
        // Smart search's model (not a library: the user adds its files) is listed under its own licence, in "Models".
        assertEquals(OpenSourceLicences.Licence.entries.toSet(), (OpenSourceLicences.all + OpenSourceLicences.models).map { it.licence }.toSet())
        for (licence in OpenSourceLicences.Licence.entries) {
            val text = File("src/main/res/raw/${licence.file}.txt")
            assertTrue("${licence.file}.txt is missing", text.isFile)
            assertTrue(licence.name, licence.marker in text.readText())
        }
        assertTrue(File("src/main/res/raw/licence_apache_2_0.txt").readText().contains("END OF TERMS AND CONDITIONS"))
    }

    @Test
    fun reflowJoinsHardWrappedLinesIntoParagraphs() {
        val text = "   1. Definitions.\n\n      \"License\" shall mean the terms\n      and conditions.\n\nTHE SOFTWARE IS  PROVIDED\n\"AS IS\".\n"
        assertEquals("1. Definitions.\n\n\"License\" shall mean the terms and conditions.\n\nTHE SOFTWARE IS PROVIDED \"AS IS\".", OpenSourceLicences.reflow(text))
    }

    @Test
    fun reflowKeepsListItemsAndCentredHeadingLinesApart() {
        val bsd = "are\nmet:\n\n    * Redistributions of source code must retain\nthe notice.\n    * Neither the name\nof Google.\n"
        assertEquals("are met:\n\n* Redistributions of source code must retain the notice.\n* Neither the name of Google.", OpenSourceLicences.reflow(bsd))
        val header = "                                 Apache License\n                           Version 2.0, January 2004\n                        http://www.apache.org/licenses/\n\n   TERMS"
        assertEquals("Apache License\nVersion 2.0, January 2004\nhttp://www.apache.org/licenses/\n\nTERMS", OpenSourceLicences.reflow(header))
    }

    @Test
    fun reflowKeepsEveryWordOfEachShippedText() {
        for (licence in OpenSourceLicences.Licence.entries) {
            val raw = File("src/main/res/raw/${licence.file}.txt").readText()
            val words = { s: String -> s.split(Regex("\\s+")).filter { it.isNotEmpty() } }
            assertEquals(licence.name, words(raw), words(OpenSourceLicences.reflow(raw)))
        }
    }

    @Test
    fun theModelsAreListedWithTheirLicencesButAreNoLibraries() {
        // People's two, Smart search's one, and the cut-out's U-2-Net (more may follow: only the shape is pinned).
        assertTrue(OpenSourceLicences.models.size >= 4)
        assertTrue(OpenSourceLicences.models.any { it.name.contains("U-2-Net") && it.licence == OpenSourceLicences.Licence.APACHE_2 })
        assertTrue(OpenSourceLicences.models.all { it.groups.isEmpty() })
        val yunet = OpenSourceLicences.models.single { it.licence == OpenSourceLicences.Licence.MIT_YUNET }
        assertTrue(yunet.name.contains("YuNet"))
        assertTrue(File("src/main/res/raw/licence_mit_yunet.txt").readText().contains("Permission is hereby granted, free of charge"))
        val clip = OpenSourceLicences.models.single { it.licence == OpenSourceLicences.Licence.MIT_CLIP }
        assertEquals(OpenSourceLicences.Licence.MIT_CLIP, clip.licence)
        assertTrue(clip.groups.isEmpty())
        assertTrue(OpenSourceLicences.all.none { it.licence == OpenSourceLicences.Licence.MIT_CLIP })
        assertTrue(File("src/main/res/raw/licence_mit_clip.txt").readText().contains("Permission is hereby granted, free of charge"))
    }

    @Test
    fun thePageGroupsLibrariesByLicence() {
        val byLicence = OpenSourceLicences.byLicence()
        assertEquals(OpenSourceLicences.Licence.APACHE_2, byLicence.first().first)
        assertEquals(OpenSourceLicences.all.size, byLicence.sumOf { it.second.size })
        assertTrue(byLicence.all { (_, libs) -> libs.isNotEmpty() })
    }
}
