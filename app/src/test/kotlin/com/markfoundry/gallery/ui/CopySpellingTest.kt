package com.markfoundry.gallery.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One spelling on screen, in the store copy and on the site: UK (owner decision, 28 Dec 2026, settings-32). The app says
 * "Favourites" (the collection, "Add to Favourites"), "colour", "licence" (the noun), "grey", "centre", "organise",
 * "behaviour" and "neighbour", so no string the user reads says the US form. What is not copy stays as the platform and the
 * code have it: identifiers, keys, MediaStore column names, quoted proper names ("Apache License 2.0", "PolyForm Strict
 * License"), and the keyword lists that let a US reader type "favorite" or "color" into Search and Settings search.
 *
 * A string counts as copy when it has a space in it or starts with a capital letter (a one-word lowercase string is a key or a
 * keyword). Add a word to [US_FORMS] when a new US form turns up; add to [NAMES] only a proper name or a quoted term.
 */
class CopySpellingTest {
    private val main = File("src/main/kotlin/com/markfoundry/gallery")
    private val root = File("..")
    private val literal = Regex(""""([^"\\]|\\.)*"""")

    /** The US spelling of each word the UK one differs on, as a whole word (the UK forms are never in it). */
    private val US_FORMS = Regex(
        """\b(favorite[sd]?|colors?|colored|colorful|grays?|centers?|centered|catalogs?|organize[sd]?|organizers?|behaviors?|neighbors?|licenses?|""" +
            """customize[sd]?|optimize[sd]?|analyze[sd]?|summarize[sd]?|personalize[sd]?|minimize[sd]?|maximize[sd]?|""" +
            """recognize[sd]?|recognizers?|canceled|labeled)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Proper names and quoted terms that keep their own spelling (a licence's official title, an upstream model's part). */
    private val NAMES = listOf(
        "PolyForm Strict License", "Apache License", "MIT License", "BSD 3-Clause License",
        "text detector and recognizer", // the library's name in NOTICE and Licences (PP-OCRv4 as its authors name it)
    )

    /** Messages for the developer, never shown (a model that failed to load) and SQL column names: not copy. */
    private val INTERNAL_PREFIXES = listOf("OCR: ")
    private val INTERNAL_FILES = setOf("data/SqliteIndexStore.kt")

    /** Keyword lists hold a US form on purpose, so a reader who types it still finds the page: a literal with a space is one of these. */
    private val KEYWORDS = setOf("license text", "licence text")

    /**
     * Paths of work this pass was not allowed to touch (Free up space copy: nine strings still say "favorites"): next to move to UK.
     * [theExemptPathsStillOweAFix] fails when one of them is clean, so the exemption goes with the last fix.
     */
    private val owed = listOf("ui/freeup/")

    private fun isCopy(s: String) = s.contains(' ') || s.firstOrNull()?.isUpperCase() == true

    /** "file:line: literal" for every US form in a copy string of the Kotlin sources under [prefixes]. */
    private fun inKotlin(under: (String) -> Boolean): List<String> =
        main.walkTopDown().filter { it.isFile && it.extension == "kt" && it.relativeTo(main).invariantSeparatorsPath.let { p -> under(p) && p !in INTERNAL_FILES } }.flatMap { f ->
            f.readLines().withIndex().flatMap { (i, raw) ->
                if (raw.trimStart().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }) return@flatMap emptyList<String>()
                literal.findAll(raw.substringBefore("//")).map { it.value.trim('"') }
                    .filter { isCopy(it) && it.lowercase() !in KEYWORDS && INTERNAL_PREFIXES.none(it::startsWith) }
                    .filter { usForm(it) != null }
                    .map { "${f.relativeTo(main).invariantSeparatorsPath}:${i + 1}: $it" }.toList()
            }
        }.toList()

    private fun usForm(text: String): String? {
        var t = text
        for (n in NAMES) t = t.replace(n, "", ignoreCase = true)
        return US_FORMS.find(t)?.value
    }

    @Test
    fun theCopyIsInUkSpelling() {
        val found = inKotlin { path -> owed.none { path.startsWith(it) } }
        assertTrue("Say the UK spelling on screen (see CopySpellingTest):\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theCopyNamesFavouritesAndNeverFavorites() {
        val collection = File(main, "domain/Albums.kt").readText()
        assertTrue(collection.contains("FAVORITES(\"Favourites\")"))
        assertTrue(File(main, "ui/components/SelectionBar.kt").readText().contains("\"Add to Favourites\""))
        // A US reader still finds the collection by typing the word they know.
        val keywords = File(main, "domain/Search.kt").readText()
        assertTrue(keywords.contains("\"favorite\"") && keywords.contains("\"favourite\""))
        val settings = File(main, "settings/SettingsRegistry.kt").readText()
        assertTrue(settings.contains("listOf(\"favorite\", \"favourite\", \"heart\""))
    }

    @Test
    fun theExemptPathsStillOweAFix() {
        val stale = owed.filter { prefix -> !File(main, prefix).exists() || inKotlin { it.startsWith(prefix) }.isEmpty() }
        assertTrue("Drop from `owed` (gone or already clean): $stale", stale.isEmpty())
    }

    @Test
    fun theScannerSeesTheUsFormsAndSparesNamesAndKeys() {
        assertEquals("Favorites", usForm("Add to Favorites"))
        assertEquals("color", usForm("The color of the heart"))
        assertEquals("licenses", usForm("Open source licenses"))
        assertEquals("Gray", usForm("Gray"))
        assertEquals(null, usForm("Add to Favourites"))
        assertEquals(null, usForm("Theme and colour, licences, grey"))
        assertEquals(null, usForm("Under the PolyForm Strict License 1.0.0"))
        assertEquals(null, usForm("Apache License 2.0 (RapidOCR)"))
        assertEquals(null, usForm("PP-OCRv4 text detector and recognizer (Live Text)"))
        assertTrue(!isCopy("favorite") && isCopy("favorite marks") && isCopy("Favorites"))
        assertTrue(US_FORMS.containsMatchIn("favorite") && !US_FORMS.containsMatchIn("favourite"))
    }

    @Test
    fun theStoreCopyTheSiteAndTheReadmeAreInUkSpelling() {
        val files = listOf(
            "README.md", "site/index.html", "site/privacy.html", "docs/play/LISTING.md", "docs/play/PRIVACY-POLICY.md",
            "docs/play/PERMISSIONS.md", "docs/play/DATA-SAFETY.md", "docs/play/CONTENT-RATING.md", "docs/play/TARGET-AUDIENCE.md",
        )
        val found = files.flatMap { name ->
            val file = File(root, name)
            assertTrue("$name is not there", file.isFile)
            prose(file).mapNotNull { (line, text) -> usForm(text)?.let { "$name:$line: $it" } }
        }
        assertTrue("Say the UK spelling in the copy:\n" + found.joinToString("\n"), found.isEmpty())
    }

    /** The reader's text of [file], line by line: no code spans, link targets, tags, style or script blocks, file names. */
    private fun prose(file: File): List<Pair<Int, String>> {
        var hidden = false
        return file.readLines().withIndex().mapNotNull { (i, raw) ->
            var line = raw
            if (file.extension == "html") {
                if (Regex("""<(style|script)\b""").containsMatchIn(line)) hidden = true
                val inside = hidden
                if (Regex("""</(style|script)>""").containsMatchIn(line)) hidden = false
                if (inside) return@mapNotNull null
                line = line.replace(Regex("""<[^>]*>"""), " ")
            }
            line = line.replace(Regex("""`[^`]*`"""), " ").replace(Regex("""\]\([^)]*\)"""), "]").replace(Regex("""\b(LICENSE|NOTICE)\b|\blicenses/"""), " ")
            (i + 1) to line
        }
    }
}
