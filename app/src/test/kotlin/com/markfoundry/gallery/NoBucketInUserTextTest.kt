package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The word a user reads is cloud ("your cloud", "the cloud backup", "in the cloud"), never the storage term of the providers (owner, 31 Dec).
 * This reads every string literal of the app's own Kotlin sources (comments and the code inside a template left out) and the app's resources
 * and manifest (comments left out), and fails with file:line for each one that holds the word, whatever its case.
 * [allowed] names the exceptions, each with its reason: the one setup field that asks for the name as the provider's console shows it and the
 * lines that send the user to that console, the hidden search word, and text no user reads (log lines, stored keys, a column name).
 * A phrase of the list that is no longer in its file fails too, so the list cannot go stale. Identifiers are not literals and are not read.
 */
class NoBucketInUserTextTest {
    private val word = Regex("bucket", RegexOption.IGNORE_CASE)

    private val field = "the setup field keeps the provider's own word, with a line under it that says what it is; these name that field"
    private val console = "a step the user does in the provider's console, where the storage is called this"
    private val log = "a log line: no screen shows it"

    /** file (under the app's package) to the phrases that may hold the word, each with its reason. A phrase in quotes is a whole literal: nothing longer passes by it. */
    private val allowed: Map<String, Map<String, String>> = mapOf(
        "ui/backup/CloudText.kt" to mapOf(
            "Bucket name" to field,
            "create a bucket (private)" to console, "restrict it to that one bucket" to console, "--bucket <bucket>" to console,
            "on the bucket's page" to console, "A Backblaze bucket keeps" to console, "A bucket with the EU jurisdiction" to console,
            "for the one bucket" to console, "the bucket's region" to console, "write that one bucket" to console,
        ),
        "backup/cloud/CloudSetupFlow.kt" to mapOf("bucket name" to field, ", bucket=" to "the form's own text for a debugger, never shown"),
        "backup/BackupStatus.kt" to mapOf("bucket name" to field),
        "settings/PrivacyReport.kt" to mapOf("bucket name" to field),
        "settings/SettingsRegistry.kt" to mapOf("\"bucket\"" to "a hidden search word: someone who knows the provider's term still finds the page"),
        "freeup/FreeUp.kt" to mapOf("move: the bucket cannot be checked now" to log),
        "freeup/FreeUpWorker.kt" to mapOf("doWork: the bucket cannot be checked" to log),
        "backup/BackupWorker.kt" to mapOf("doWork: the bucket could not be reached" to log),
        "backup/selected/SelectedRun.kt" to mapOf("ended: the bucket's index does not list" to log),
        "freeup/FreeUpEngine.kt" to mapOf("\"BUCKET_\"" to "the start of a refusal's own name in code"),
        "data/SqliteIndexStore.kt" to mapOf("bucket TEXT NOT NULL" to "a column of the index (Android's word for a folder)", "duration, bucket, path" to "the same column, read"),
        "domain/CloudConfig.kt" to mapOf("\"bucket\"" to "a key of the settings file", "\"consentBucket\"" to "a key of the settings file"),
    )

    /** One string literal: the line it starts on and its text as written between the quotes, a template's code replaced by a space. */
    private class Literal(val line: Int, val text: String)

    /** The string literals of Kotlin [src]. Comments are skipped, and so is the code inside `${}` and after `$` (its own literals are read). */
    private fun literals(src: String): List<Literal> {
        val out = ArrayList<Literal>()
        val n = src.length
        var line = 1
        fun at(i: Int, s: String) = src.startsWith(s, i)
        lateinit var string: (Int, Boolean) -> Int
        fun code(from: Int, inTemplate: Boolean): Int {
            var i = from
            var depth = 0
            while (i < n) {
                val c = src[i]
                when {
                    c == '\n' -> { line++; i++ }
                    at(i, "//") -> i = src.indexOf('\n', i).let { if (it < 0) n else it }
                    at(i, "/*") -> {
                        var open = 1
                        i += 2
                        while (i < n && open > 0) {
                            when {
                                at(i, "/*") -> { open++; i += 2 }
                                at(i, "*/") -> { open--; i += 2 }
                                else -> { if (src[i] == '\n') line++; i++ }
                            }
                        }
                    }
                    at(i, "\"\"\"") -> i = string(i + 3, true)
                    c == '"' -> i = string(i + 1, false)
                    c == '\'' -> {
                        var j = i + if (i + 1 < n && src[i + 1] == '\\') 3 else 2
                        while (j < n && src[j] != '\'' && src[j] != '\n') j++
                        i = j + 1
                    }
                    c == '`' -> i = src.indexOf('`', i + 1).let { if (it < 0) n else it + 1 }
                    inTemplate && c == '{' -> { depth++; i++ }
                    inTemplate && c == '}' -> { if (depth == 0) return i + 1; depth--; i++ }
                    else -> i++
                }
            }
            return i
        }
        string = { from, raw ->
            var i = from
            val start = line
            val text = StringBuilder()
            while (i < n) {
                val c = src[i]
                if (raw && at(i, "\"\"\"")) {
                    i += 3
                    while (i < n && src[i] == '"') i++
                    break
                }
                if (!raw && c == '"') { i++; break }
                if (!raw && c == '\\') { text.append(src, i, minOf(i + 2, n)); i += 2; continue }
                if (c == '$' && i + 1 < n && src[i + 1] == '{') { text.append(' '); i = code(i + 2, true); continue }
                if (c == '$' && i + 1 < n && (src[i + 1].isLetter() || src[i + 1] == '_')) {
                    i++
                    while (i < n && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    text.append(' ')
                    continue
                }
                if (c == '\n') line++
                text.append(c)
                i++
            }
            out += Literal(start, text.toString())
            i
        }
        code(0, false)
        return out
    }

    /** The places in [src] (a file at [path]) where a literal holds the word outside the phrases [path] may use: `path:line: text`. */
    private fun hits(path: String, src: String): List<String> {
        val (whole, part) = allowed[path].orEmpty().keys.partition { it.startsWith('"') }
        return literals(src).filter { lit -> "\"${lit.text}\"" !in whole && word.containsMatchIn(part.fold(lit.text) { rest, phrase -> rest.replace(phrase, " ") }) }
            .map { "$path:${it.line}: ${it.text.trim().take(120)}" }
    }

    @Test
    fun noStringOfTheAppSaysBucket() {
        val found = SourceScan.appFiles().flatMap { (path, file) -> hits(path, file.readText()) }
        assertTrue(
            "say cloud (\"your cloud\", \"the cloud backup\", \"in the cloud\"); only text no user reads, or the provider's own field, goes in the list with a reason:\n" + found.joinToString("\n"),
            found.isEmpty(),
        )
    }

    @Test
    fun noResourceAndNoManifestLineSaysBucket() {
        val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        val files = File("src/main/res").walkTopDown().filter { it.isFile && it.extension == "xml" }.toList() + File("src/main/AndroidManifest.xml")
        assertTrue("the resources and the manifest are read", files.size > 1 && files.all { it.isFile })
        // A comment keeps its line breaks, so a line number still points at the file's own line.
        val found = files.flatMap { f ->
            comment.replace(f.readText()) { m -> m.value.filter { it == '\n' } }.lines()
                .mapIndexedNotNull { i, l -> if (word.containsMatchIn(l)) "${f.invariantSeparatorsPath}:${i + 1}: ${l.trim().take(120)}" else null }
        }
        assertTrue(found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun everyAllowedPhraseIsStillInItsFile() {
        val files = SourceScan.appFiles().toMap()
        val stale = allowed.flatMap { (path, phrases) ->
            val text = files[path]?.readText() ?: return@flatMap listOf("$path is gone")
            phrases.keys.filter { it !in text }.map { "$path no longer holds: $it" }
        }
        assertTrue(stale.joinToString("\n"), stale.isEmpty())
        assertTrue("every exception has a reason", allowed.values.all { m -> m.values.all { it.isNotBlank() } })
    }

    @Test
    fun theScanReadsLiteralsOnly() {
        val q = "\"\"\""
        val src = listOf(
            "// a bucket in a comment",
            "/* and a bucket /* in a nested */ one */",
            "val bucket = \"in your cloud\"",
            "val a = \"your Bucket is full\" // bucket",
            "val b = \"to \$bucket and \${bucket.name + \"a BUCKET inside\"} only\"",
            "val c = $q",
            "  the bucket, raw",
            "$q",
            "val d = 'b'; val e = \"quote \\\" then bucket\"",
        ).joinToString("\n")
        assertEquals(
            listOf("x/Y.kt:4: your Bucket is full", "x/Y.kt:5: a BUCKET inside", "x/Y.kt:6: the bucket, raw", "x/Y.kt:9: quote \\\" then bucket"),
            hits("x/Y.kt", src),
        )
        assertEquals("an allowed phrase covers only itself", listOf("ui/backup/CloudText.kt:1: Bucket name of the bucket"), hits("ui/backup/CloudText.kt", "val a = \"Bucket name\" + \"Bucket name of the bucket\""))
    }
}
