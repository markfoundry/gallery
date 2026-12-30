package com.markfoundry.sealedbucket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The house rules for words, over every text file of the package (both modules' sources of every set, their build files, the
 * vectors with their README, and its API page): no em or en dash, UK spelling, no part of the phone maker whose design the app's look was drawn from, and
 * no person's name (the publisher is `markfoundry`). The app's own guards (`BrandGuardTest`, `CopySpellingTest`, `NoPersonalNameTest`) say
 * the same of the app; these keep saying it when the package is a repository of its own. The words that must not appear are built from
 * pieces here, so this file does not match itself.
 */
class PackageTextTest {
    private val files = PackageSource.textFiles()

    private fun lines() = files.asSequence().flatMap { f -> f.readLines().withIndex().map { (i, l) -> Triple(f, i + 1, l) } }

    private fun hits(rule: (String) -> Boolean): List<String> =
        lines().filter { (_, _, l) -> rule(l) }.map { (f, n, l) -> "${f.path}:$n: ${l.trim().take(100)}" }.toList()

    /** This file names the US forms and the licence titles it looks for; only the spelling rule passes over it. */
    private val self = "PackageTextTest.kt"

    private val dashes = charArrayOf('\u2014', '\u2013')

    /** The US spelling of each word the UK one differs on (the app's `CopySpellingTest` list), as a whole word. */
    private val usForms = Regex(
        """\b(favorite[sd]?|colors?|colored|colorful|grays?|centers?|centered|catalogs?|organize[sd]?|organizers?|behaviors?|neighbors?|licenses?|""" +
            """customize[sd]?|optimize[sd]?|analyze[sd]?|summarize[sd]?|personalize[sd]?|minimize[sd]?|maximize[sd]?|""" +
            """recognize[sd]?|recognizers?|canceled|labeled)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Names that keep their own spelling: a licence's official title, and a CSS feature the share viewer's spec names. */
    private val names = listOf("Apache License", "MIT License", "PolyForm Strict License", "prefers-color-scheme")

    private val maker = "noth" + "ing"
    private val brand = listOf(
        Regex("""\b$maker[\s_-]*(os|phone|ear|glyph|font)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bn${"dot"}\b""", RegexOption.IGNORE_CASE),
        Regex("""\bn${"type"}[\s_-]*82\b""", RegexOption.IGNORE_CASE),
    )
    private val theirRed = Regex("""D7${"1921"}""", RegexOption.IGNORE_CASE)

    private val person = Regex("(?i)\\b(" + "priy" + "anshu|" + "gar" + "g|" + "priy" + "ans-hu)\\b")

    internal fun usForm(text: String): String? = usForms.find(names.fold(text) { t, n -> t.replace(n, "", ignoreCase = true) })?.value

    @Test
    fun noEmOrEnDash() {
        assertEquals("write a colon, a comma or two sentences instead of a dash:", emptyList<String>(), hits { l -> l.any { it in dashes } })
    }

    @Test
    fun ukSpellingInTheDocsTheCommentsAndTheStrings() {
        // The package is plain Kotlin with no platform names in its way, so every word of every file is held to it, code included.
        assertEquals("say the UK spelling:", emptyList<String>(), hits { usForm(it) != null }.filterNot { it.substringBefore(':').endsWith("/$self") })
    }

    @Test
    fun noPartOfThePhoneMakersBrand() {
        assertEquals("forbidden names (the app's DESIGN-DOT guardrails):", emptyList<String>(), hits { l -> brand.any { it.containsMatchIn(l) } })
        val main = PackageSource.codeRoots("main").flatMap { r -> r.walkTopDown().filter { it.isFile && theirRed.containsMatchIn(it.readText()) }.map { it.path }.toList() }
        assertEquals("a colour that is not ours:", emptyList<String>(), main)
    }

    @Test
    fun noPersonsName() {
        assertEquals("write the publisher, markfoundry, not a person:", emptyList<String>(), hits { person.containsMatchIn(it) })
    }

    @Test
    fun theScanReadsEveryPartOfThePackage() {
        // An empty scan would pass for the wrong reason, and a module or the vectors left out would not be read at all.
        val seen = files.map { it.canonicalFile.invariantSeparatorsPath }
        for (end in listOf(
            "/kotlin/core/build.gradle.kts", "/kotlin/core/src/main/kotlin/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt",
            "/kotlin/core/src/testFixtures/kotlin/com/markfoundry/sealedbucket/backup/cloud/HarnessKit.kt", "/kotlin/core/src/test/kotlin/com/markfoundry/sealedbucket/PackageTextTest.kt",
            "/kotlin/transport-jdk/build.gradle.kts", "/kotlin/transport-jdk/src/main/kotlin/com/markfoundry/sealedbucket/net/JdkTransport.kt",
            "/kotlin/transport-jdk/src/testFixtures/kotlin/com/markfoundry/sealedbucket/net/LoopbackNet.kt", "/vectors/README.md", "/PACKAGE_API.md", "/spec/FORMAT.md", "/spec/WEB_SHARING.md",
            "/kotlin/rust-bridge/build.gradle.kts", "/kotlin/rust-bridge/src/main/kotlin/com/markfoundry/sealedbucket/backup/cloud/rust/RustFormat.kt",
            "/kotlin/rust-bridge/src/test/kotlin/com/markfoundry/sealedbucket/backup/cloud/rust/RustBridgeSmokeTest.kt",
        )) {
            assertTrue(end, seen.any { it.endsWith(end) })
        }
        // The generator's file is the one text of the package that is not ours.
        assertTrue(seen.none { "/kotlin/rust-bridge/src/generated/" in it })
        assertTrue(File("../rust-bridge/src/generated").isDirectory)
        assertTrue("${files.size} files", files.size > 150)
        assertTrue(seen.none { "/build/" in it })
    }

    @Test
    fun theScannerSeesWhatItShould() {
        assertEquals("color", usForm("Pick a color"))
        assertEquals("canceled", usForm("the share was canceled"))
        assertEquals(null, usForm("Pick a colour, the share was cancelled"))
        assertEquals(null, usForm("under the Apache License 2.0"))
        assertTrue(brand.any { it.containsMatchIn("inspired by ${maker.uppercase()} OS") } && brand.any { it.containsMatchIn("an ${"N"}dot face") })
        assertTrue(brand.none { it.containsMatchIn("nothing here yet, there is nothing to show") })
        assertTrue(person.containsMatchIn("Copyright (c) 2026 " + "Priy" + "anshu " + "Gar" + "g") && !person.containsMatchIn("Copyright (c) 2026 markfoundry"))
        assertTrue("a \u2014 b".any { it in dashes } && "a \u2013 b".any { it in dashes } && "a - b".none { it in dashes })
    }
}
