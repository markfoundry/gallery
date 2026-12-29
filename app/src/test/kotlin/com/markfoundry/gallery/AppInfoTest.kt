package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Renaming the app is one line (`appName` in gradle.properties) plus the launcher icon: the launcher label is generated from it,
 * every screen text takes it from [AppInfo], and the start of the Vault file names from [AppInfo.SLUG].
 *
 * The working name is also an ordinary English word ("Photos" the plural noun: "Photos and videos", "Motion Photos"), so this scan
 * looks for the NAME in the places a sentence puts a name: after "in", "of", "for", "allow", "About", "Uninstalling", "newer", and
 * before a verb ("Photos asks", "Photos cannot"). The plural noun is left alone. A new text that spells the name out fails here;
 * write `${AppInfo.NAME}` in it (a `const val` template is fine: the name is a constant).
 */
class AppInfoTest {
    private val props = File("../gradle.properties").readLines().filter { "=" in it && !it.trimStart().startsWith("#") }
        .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }

    /** The word is the NAME when it follows one of these words, or comes before one of these verbs. */
    private fun nameAtPosition(word: String) = Regex(
        """(?<![\w$])(?:(?<=\b[Ii]n )|(?<=\bof )|(?<=\bfor )|(?<=\ballow )|(?<=\bUninstalling )|(?<=\bAbout )|(?<=\bnewer )|(?<=\bno ))${Regex.escape(word)}\b""" +
            """|(?<![\w$])${Regex.escape(word)}(?= (?:asks|goes|finds|downloads|keeps|expects|refused|lists|reads|cannot|can't|can|could|restarted|needs|plays|will|makes|is built|only|does not|knows|settings|remembers|shows|stores|never|always|has|is)\b)""",
    )

    private val literal = Regex(""""(?:[^"\\\n]|\\.)*"""")

    private fun hits(word: String): List<String> {
        val pattern = nameAtPosition(word)
        return SourceScan.allFiles().flatMap { (rel, f) ->
            f.readLines().withIndex().filter { (_, l) -> l.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") } }
                .flatMap { (i, l) -> literal.findAll(l).filter { pattern.containsMatchIn(it.value) }.map { "$rel:${i + 1}: ${it.value.take(100)}" }.toList() }
        }
    }

    @Test
    fun noScreenTextSpellsTheNameOut() {
        val name = props.getValue("appName")
        assertEquals(
            "Write \${AppInfo.NAME} where a text says the app's name (the plural noun \"photos\" stays as it is):",
            emptyList<String>(), hits(name),
        )
    }

    @Test
    fun theNameComesFromOneLineAndNothingElseDefinesTheLabel() {
        assertEquals(props.getValue("appName"), AppInfo.NAME)
        assertEquals(props.getValue("appNameIsFinal").toBooleanStrict(), AppInfo.NAME_IS_FINAL)
        assertEquals(AppInfo.NAME.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-'), AppInfo.SLUG)
        val strings = File("src/main/res").walkTopDown().filter { it.isFile && it.extension == "xml" }.filter { """name="app_name"""" in it.readText() && it.path.contains("values") }.map { it.path }.toList()
        assertEquals("app_name is generated from gradle.properties: no values file may define it", emptyList<String>(), strings)
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("""android:label="@string/app_name""""))
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val pattern = nameAtPosition("Photos")
        for (name in listOf("Photos asks before it downloads", "Date set in Photos", "About Photos", "a newer Photos than this", "allow Photos to read")) {
            assertTrue(name, pattern.containsMatchIn(name))
        }
        for (word in listOf("Photos and videos", "Motion Photos", "Photos you tag appear here", "Photos from anywhere", "Photos are not changed", "Photos by hour of the day")) {
            assertFalse(word, pattern.containsMatchIn(word))
        }
    }
}
