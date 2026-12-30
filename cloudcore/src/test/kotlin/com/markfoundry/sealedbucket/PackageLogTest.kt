package com.markfoundry.sealedbucket

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The package's own log rule, over the main code and the test fixtures of both its modules (the fixtures ship in a host's debug build):
 * a line of the cloud code says what happened with counts, ids, class names and reasons, never an exception's text, a name, a path, an
 * address, a tag, a key, the code or where the bucket is. The code logs only through [com.markfoundry.sealedbucket.backup.cloud.CoreLog]
 * (the host decides where a line goes), never to the console, and every value of that type is called `log`, so this scan finds every
 * call. A message is read whole: a comma inside the string or a template is not the end of it.
 */
class PackageLogTest {
    private val roots = PackageSource.codeRoots("main", "testFixtures")

    /**
     * Whole objects: a data class prints all its fields, the name and path of a photo included, so none may be put into a line as it is.
     * A field of one (`${item.id}`) is fine; `$item.id` is the whole object followed by text, so it is not.
     */
    private val objects = "item|items|source|sources|record|records|entry|entries|photo|photos|asset|assets|candidate|candidates|planned|config|folder|dir|document|doc|names|tags"

    /** Fields and calls that can hold what must not be logged (the app's `LogHygieneTest` forbids the same). */
    private val risky = Regex(
        """\.(message|localizedMessage|name|displayName|fileName|path|absolutePath|canonicalPath|uri|label|tags?|text|title|query|caption|address|key|relativePath)\b""" +
            """|\bUri\b|\$(e|x|t|ex|error|err|throwable|uri|path|name|file|tag|text|label|title|query|address)\b|\$\{(e|x|t|ex|error|err|throwable)\}""" +
            """|\$($objects)\b|\$\{($objects)\}""",
    )

    /** What a cloud line must never carry: the key, the secret, the code, the master key, or where the bucket is. */
    private val cloudSecrets = Regex("""\$\{?[A-Za-z0-9_.?!]*(secret|keyId|master|recovery|credentials|password|bucket|host|prefix|endpoint|code\b)[A-Za-z0-9_.?!]*""", RegexOption.IGNORE_CASE)

    /** file to the snippets it may log, with the reason (none now); an entry that matches nothing fails too. */
    private val allowed: Map<String, Map<String, String>> = emptyMap()

    private val call = Regex("""(?<![\w.])log\.([diw])\(""")

    /** (file, line, message) of every `log.d/i/w(tag, message)` in [text]; a call with another shape is reported as its own text. */
    internal fun messages(rel: String, text: String): List<Triple<String, Int, String>> = call.findAll(text).map { m ->
        val args = PackageSource.args(text, m.range.last)
        val line = text.substring(0, m.range.first).count { it == '\n' } + 1
        Triple(rel, line, if (args.size == 2) args[1] else "<not (tag, message): ${args.joinToString(" | ")}>")
    }.toList()

    private fun all(): List<Triple<String, Int, String>> =
        PackageSource.kotlin(roots).flatMap { (rel, f) -> messages(rel, PackageSource.withoutComments(f.readText())) }

    internal fun hits(rel: String, message: String): List<String> =
        (risky.findAll(message) + cloudSecrets.findAll(message)).map { it.value }.toSet()
            .filter { allowed[rel]?.containsKey(it) != true } + listOfNotNull(message.takeIf { it.startsWith("<not ") })

    @Test
    fun noCoreLogLineCarriesANameAPathAnExceptionTextAKeyOrTheBucket() {
        val bad = all().mapNotNull { (rel, line, message) ->
            hits(rel, message).takeIf { it.isNotEmpty() }?.let { "$rel:$line: ${it.joinToString()} in: ${message.take(120)}" }
        }
        assertEquals(
            "Log counts, ids, class names and reasons (an exception's class: e.javaClass.simpleName). If a hit is not private, list it in `allowed` with the reason:",
            emptyList<String>(), bad,
        )
    }

    @Test
    fun theScanReadsTheLinesOfTheRunTheLibraryTheRestoreAndTheShares() {
        // An empty scan would pass for the wrong reason.
        val files = all().map { it.first }.toSet()
        for (f in listOf("cloudcore/backup/cloud/S3Client.kt", "cloudcore/backup/cloud/BucketBackupTarget.kt", "cloudcore/backup/cloud/library/LibraryIndex.kt", "cloudcore/backup/cloud/library/LibraryVisit.kt", "cloudcore/backup/cloud/restore/RestoreEngine.kt", "cloudcore/backup/cloud/share/ShareCreator.kt")) {
            assertTrue("$f: $files", f in files)
        }
        assertTrue("${all().size} calls", all().size >= 25)
        // The main code of all three modules and the fixtures of the two that have them are read (the JDK module and the Rust bridge log nothing now; a line they add is read).
        assertEquals(5, roots.size)
        assertTrue(PackageSource.kotlin(roots).any { it.first == "cloudcore-jdk/net/JdkTransport.kt" })
    }

    @Test
    fun theAllowListHasNoStaleEntries() {
        val used = all().flatMap { (rel, _, message) -> (risky.findAll(message) + cloudSecrets.findAll(message)).map { rel to it.value } }.toSet()
        val stale = allowed.flatMap { (file, names) -> names.keys.filter { (file to it) !in used }.map { "$file: $it" } }
        assertEquals("allowed entries that match nothing any more:", emptyList<String>(), stale)
    }

    @Test
    fun theCodeLogsOnlyThroughCoreLog() {
        val bad = PackageSource.kotlin(roots).filter { (_, f) ->
            Regex("""android\.util\.Log\b|System\.(out|err)\b|printStackTrace\(|(?<![\w.])print(ln)?\(""").containsMatchIn(PackageSource.withoutComments(f.readText()))
        }.map { it.first }
        assertEquals("Log through CoreLog, never to the console:", emptyList<String>(), bad)
    }

    @Test
    fun everyCoreLogIsCalledLogSoTheScanFindsItsCalls() {
        // A parameter or property of type CoreLog (not a class that is one: `object None : CoreLog {`).
        val holder = Regex("""(\w+)\s*:\s*CoreLog\b(?!\s*\{)""")
        val bad = PackageSource.kotlin(roots).flatMap { (rel, f) ->
            holder.findAll(PackageSource.withoutComments(f.readText())).map { it.groupValues[1] }.filter { it != "log" }.map { "$rel: $it" }.toList()
        }
        assertEquals("call every CoreLog `log`:", emptyList<String>(), bad)
        assertTrue(PackageSource.kotlin(roots).count { (_, f) -> holder.containsMatchIn(f.readText()) } >= 10)
    }

    @Test
    fun aMessageIsReadPastItsFirstComma() {
        // The comma gap: a split on every comma read only `"read: failed` of this line and missed the exception's text after it.
        val gap = "class X { fun f(e: Exception) { log.w(TAG, \"read: failed, \${e.message}\") } }"
        val message = messages("x.kt", gap).single().third
        assertEquals("\"read: failed, \${e.message}\"", message)
        assertEquals(listOf(".message"), hits("x.kt", message))
        // A comma inside a template's call is not the end either, and a fine line stays fine.
        val inner = "log.i(TAG, \"n=\${listOf(1, 2).size}, at \${f.path}\")"
        assertEquals(listOf(".path"), hits("x.kt", messages("x.kt", inner).single().third))
        assertEquals(emptyList<String>(), hits("x.kt", messages("x.kt", "log.i(TAG, \"read: \${items.size} items, \${e.javaClass.simpleName}\")").single().third))
        // A call that does not take (tag, message) is reported, not passed.
        assertTrue(hits("x.kt", messages("x.kt", "log.i(\"only one\")").single().third).isNotEmpty())
    }

    @Test
    fun theScannerSeesWhatItShould() {
        for (bad in listOf("read \${file.name}", "failed: \${e.message}", "open \$uri", "x: \$e", "doing \$item", "key \${secrets.keyId}", "bucket \$bucket", "host \${config.host}")) {
            assertTrue(bad, hits("x.kt", bad).isNotEmpty())
        }
        for (fine in listOf("id=\${item.id} \$count items in \$ms ms", "\${e.javaClass.simpleName}", "why=\${made.why}", "tier \${request.tier.number}")) {
            assertEquals(fine, emptyList<String>(), hits("x.kt", fine))
        }
        // A string that holds a comment marker or an escaped quote is still one string.
        assertEquals(listOf("TAG", "\"a // b, \\\"c\\\", d\""), PackageSource.args("log.i(TAG, \"a // b, \\\"c\\\", d\")", 5))
        assertTrue(File("src/main/kotlin/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt").isFile)
    }
}
