package com.markfoundry.gallery.log

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a release build writes to logcat (Play pre-launch reports and bug reports carry it): ids, counts, class names and
 * timings, never a file name, a path, a content address, a tag, a person's name or text read from a photo. The rules over every
 * line of code read the cloud package's modules too ([SourceScan.files]); the one about what the app makes reads the app
 * ([SourceScan.appFiles]).
 * - Every log call goes through `log/Log.kt` (which drops debug lines and throwable messages in release); nothing else may import
 *   `android.util.Log`, print to the console or print a stack trace.
 * - The message of a log call (also the `log(...)` callbacks of the engines and the `log.d/i/w(...)` of the cloud code's `CoreLog`, which
 *   end up in logcat) may not interpolate an exception's message or text, or a field that holds a name, path, address, tag or text.
 *   [allowed] lists the few that are not (a model file's name, an enum's name) with the reason, and a stale entry fails too.
 * - Every class of the cloud code the app makes is given the app's log ([AppLog]); one made without it writes nothing.
 * - No StrictMode, no debuggable flag in the manifest, no test-only component in the main source set.
 */
class LogHygieneTest {
    private val loggers = listOf("Log.v", "Log.d", "Log.i", "Log.w", "Log.e", "log", "log.d", "log.i", "log.w", "host.log.i", "host.log.w")

    /**
     * Whole objects: a data class prints all its fields, the name and path of a photo included (`BackupSource` is "relative path plus name"), so none may be
     * put into a line as it is. A field of one (`${item.id}`) is fine; `$item.id` is the whole object followed by text, so it is not.
     */
    private val objects = "item|items|source|sources|record|records|entry|entries|photo|photos|asset|assets|candidate|candidates|planned|config|folder|dir|document|doc|names|tags"

    /** Fields and calls that can hold what must not be logged. */
    private val risky = Regex(
        """\.(message|localizedMessage|name|displayName|fileName|path|absolutePath|canonicalPath|uri|label|tags?|text|title|query|caption|address|key|relativePath)\b""" +
            """|\bUri\b|\$(e|x|t|ex|error|err|throwable|uri|path|name|file|tag|text|label|title|query|address)\b|\$\{(e|x|t|ex|error|err|throwable)\}""" +
            """|\$($objects)\b|\$\{($objects)\}""",
    )

    /** file to the snippets it may log, with the reason. */
    private val allowed: Map<String, Map<String, String>> = mapOf(
        "actions/RotateEncoders.kt" to mapOf(".name" to "format.name is the enum (JPEG, PNG, ...), not a file name"),
        "actions/MediaActions.kt" to mapOf(".name" to "kind.name is the enum of the request (TRASH, DELETE, ...)"),
        "convert/ConvertEngine.kt" to mapOf(".name" to "reason.name is the enum of why a photo stays (a fixed list)"),
        "ml/smart/SmartRuntime.kt" to mapOf(".name" to "pin.name is the model file's own fixed name from the catalogue"),
        "convert/MediaIdRemap.kt" to mapOf(".name" to "store.name is the name of one of the app's own stores (tags, albums, ...)"),
        "settings/SettingsStore.kt" to mapOf(".name" to "movedAside.name is the settings file kept aside, always settings.json.bak (DurableJson.backupOf)"),
    )

    private fun lines(file: File): String = SourceScan.code(file)

    @Test
    fun everyLogCallGoesThroughTheAppsOwnLog() {
        val bad = SourceScan.files().filter { (rel, f) ->
            rel != "log/Log.kt" && Regex("""import\s+android\.util\.Log\b|android\.util\.Log\.|System\.(out|err)\b|printStackTrace\(|\bprintln\(|StrictMode""").containsMatchIn(lines(f))
        }.map { it.first }
        assertEquals("Import com.markfoundry.gallery.log.Log instead of android.util.Log, and never print to the console:", emptyList<String>(), bad)
    }

    @Test
    fun theLogFileIsWrittenOnlyThroughTheAppsOwnLog() {
        // Log.kt decides what a line says (no debug lines or throwable messages in release); a second door would bypass it.
        val bad = SourceScan.files().filter { (rel, f) ->
            !rel.startsWith("log/") && Regex("""\bLogFile\.append\(|\bLogFileWriter\(""").containsMatchIn(lines(f))
        }.map { it.first }
        assertEquals("Write to the log with com.markfoundry.gallery.log.Log, never to the log file itself:", emptyList<String>(), bad)
        val inLog = lines(File("src/main/kotlin/com/markfoundry/gallery/log/Log.kt"))
        for (level in listOf("V", "D", "I", "W", "E")) assertTrue(level, inLog.contains("LogFile.append('$level'"))
    }

    private fun messages(): List<Triple<String, Int, String>> =
        SourceScan.files().filter { it.first != "log/Log.kt" }.flatMap { (rel, f) -> messagesOf(rel, lines(f)) }

    /** (file, line, message) of every log call in [text]. */
    private fun messagesOf(rel: String, text: String): List<Triple<String, Int, String>> = loggers.flatMap { name ->
        SourceScan.calls(text, name).filter { (line, _) ->
            // `log(` must be a call of a logger callback, not the tail of another name (catalog(, dialog(): checked by the char before it.
            val at = text.lines()[line - 1]
            Regex("""(?<![\w.])${Regex.escape(name)}\(""").containsMatchIn(at) || name.startsWith("Log.")
        }.map { (line, args) ->
            // The split is by brackets only, so a comma inside the message string splits it too: everything after the tag is read,
            // not only the text before the message's first comma.
            Triple(rel, line, args.drop(if (name.contains('.')) 1 else 0).joinToString(", "))
        }
    }.filter { it.third.isNotBlank() }

    @Test
    fun aMessageIsReadPastItsFirstComma() {
        // Only "read: failed" was read of this line before, so the exception's text after the comma passed.
        val message = messagesOf("x.kt", "Log.w(TAG, \"read: failed, \${e.message}\")").single().third
        assertTrue(message, risky.findAll(message).any { it.value == ".message" })
    }

    @Test
    fun noLogMessageNamesAFileAnAddressATagOrAnExceptionText() {
        val hits = messages().mapNotNull { (rel, line, message) ->
            val found = risky.findAll(message).map { it.value }.toSet().filter { allowed[rel]?.containsKey(it) != true }
            if (found.isEmpty()) null else "$rel:$line: ${found.joinToString()} in: ${message.take(110)}"
        }
        assertEquals(
            "Log ids, counts and class names. Pass the exception as the last argument instead of putting its text in the message " +
                "(Log.w prints only its class and place in a release build). If a hit is not private, list it in `allowed` with the reason:",
            emptyList<String>(), hits,
        )
    }

    /** What a cloud log line must never carry: the key, the secret, the code, the master key, or where the bucket is. */
    private val cloudSecrets = Regex("""\$\{?[A-Za-z0-9_.?!]*(secret|keyId|master|recovery|credentials|password|bucket|host|prefix|endpoint|code\b)[A-Za-z0-9_.?!]*""", RegexOption.IGNORE_CASE)

    private fun inCloudCode(rel: String) =
        rel.startsWith("backup/cloud/") || rel.startsWith("ui/backup/") || rel.startsWith("net/Bucket") || rel == "backup/BackupWorker.kt" || rel == "domain/CloudConfig.kt" ||
            rel == "backup/BackupRunLog.kt" || rel == "backup/BackupWhy.kt" || rel == "backup/BackupPass.kt"

    @Test
    fun noCloudLogLineCarriesAKeyASecretTheCodeOrTheBucket() {
        val hits = messages().filter { (rel, _, _) -> inCloudCode(rel) }.mapNotNull { (rel, line, message) ->
            val found = cloudSecrets.findAll(message).map { it.value }.toList()
            if (found.isEmpty()) null else "$rel:$line: ${found.joinToString()} in: ${message.take(110)}"
        }
        assertEquals("A cloud log line may say that something happened and its class, never what the key, the code or the bucket is:", emptyList<String>(), hits)
        // The cloud code does log (a run that cannot be used says why), so this scan has something to look at.
        assertTrue(messages().any { (rel, _, _) -> rel == "backup/BackupWorker.kt" })
        // The lines of a run (its start, heartbeat, files and pauses) and why a repository cannot start are among what it reads.
        for (file in listOf("backup/BackupRunLog.kt", "backup/BackupPass.kt", "backup/cloud/Repository.kt")) assertTrue(file, messages().any { (rel, _, _) -> rel == file })
    }

    @Test
    fun theCloudLogScanSeesWhatItShould() {
        for (bad in listOf("key ${'$'}{secrets.keyId}", "code ${'$'}{code.text}", "bucket ${'$'}bucket", "host ${'$'}{config.host}", "m ${'$'}master", "p ${'$'}{config.prefix}")) {
            assertTrue(bad, cloudSecrets.containsMatchIn(bad))
        }
        for (fine in listOf("why=${'$'}{made.why}", "copied ${'$'}{result.copied}", "attempt=${'$'}runAttemptCount", "ended ${'$'}{result.end}")) {
            assertTrue(fine, !cloudSecrets.containsMatchIn(fine))
        }
    }

    @Test
    fun theAllowListHasNoStaleEntries() {
        val used = messages().flatMap { (rel, _, message) -> risky.findAll(message).map { rel to it.value } }.toSet()
        val stale = allowed.flatMap { (file, names) -> names.keys.filter { (file to it) !in used }.map { "$file: $it" } }
        assertEquals("allowed entries that match nothing any more:", emptyList<String>(), stale)
    }

    @Test
    fun theScannerSeesWhatItShould() {
        for (bad in listOf("""read ${'$'}{file.name}""", """failed: ${'$'}{e.message}""", """open ${'$'}uri""", """tag ${'$'}{tag.text}""", """x: ${'$'}e""")) {
            assertTrue(bad, risky.containsMatchIn(bad))
        }
        // The key of a photo and its relative path are its folder and name; a whole object prints them with everything else.
        for (bad in listOf(
            """first ${'$'}{sources.first().key}""", """at ${'$'}{s.relativePath}""", """plan ${'$'}{plan.key}""",
            """doing ${'$'}item""", """doing ${'$'}{item}""", """sources ${'$'}sources""", """sources ${'$'}{sources}""", """one ${'$'}{record}""", """dir ${'$'}dir""",
        )) {
            assertTrue(bad, risky.containsMatchIn(bad))
        }
        for (fine in listOf("""id=${'$'}{item.id} (${'$'}{item.mime}) ${'$'}count items in ${'$'}ms ms""", """${'$'}{e.javaClass.simpleName}""", """${'$'}{sources.size} files, ${'$'}{item.id}""")) {
            assertTrue(fine, !risky.containsMatchIn(fine))
        }
    }

    /**
     * The classes of the cloud code that log, as the app makes them (the saved copies through their one-per-process factory). A run's target and its
     * list are made by the package's `Repository` from the [Host] the app gives it, which passes its log on (`RepositoryTest`); so is the share
     * service's registrar, by its links (`ShareLinksTest`). A link is made by the package's `LibraryVisit`, which gives its log to the `ShareCreator`
     * it makes (`LibraryVisitLogTest`); a visit itself, its sessions, index, thumbnails, saved copies and look at the phone by the package's
     * `Repository.library`, from the same host (`RepositoryLibraryTest`); a restore's session and list by `Repository.restore` (`RestoreJobRunTest`).
     * What is left is the [Host] and the debug harness's own engine.
     */
    private val coreLoggers = listOf("Host", "RestoreEngine")

    /** The app's own sources and the debug harness's, as (path, file). */
    private fun appAndDebugSources(): List<Pair<String, File>> {
        val debug = File("src/debug/kotlin/com/markfoundry/gallery")
        return SourceScan.appFiles() + debug.walkTopDown().filter { it.isFile && it.extension == "kt" }.map { "debug/" + it.relativeTo(debug).invariantSeparatorsPath to it }
    }

    @Test
    fun theAppGivesTheCloudCodeItsOwnLog() {
        val found = HashSet<String>()
        val bad = appAndDebugSources().flatMap { (rel, f) ->
            val text = lines(f)
            coreLoggers.flatMap { name ->
                val simple = name.substringBefore('.')
                // The cloud class of that name only (the photo index is a LibraryIndex too), outside its own file (which passes its log on): the app
                // names it by an import from the package's namespace.
                val cloud = Regex("""^import com\.markfoundry\.sealedbucket\.backup\.cloud\.[\w.]*\b$simple$""", RegexOption.MULTILINE)
                if (!cloud.containsMatchIn(text) || Regex("""\bclass $simple\b""").containsMatchIn(text)) return@flatMap emptyList()
                Regex("""(?<![\w.])${Regex.escape(name)}\(""").findAll(text).mapNotNull { call ->
                    found += name
                    val given = SourceScan.args(text, call.range.last).any { it == "AppLog" || it == "log = AppLog" }
                    if (given) null else "$rel:${text.substring(0, call.range.first).count { it == '\n' } + 1}: $name"
                }.toList()
            }
        }
        assertEquals("Give AppLog to each class of the cloud code the app makes (one made without a log writes nothing):", emptyList<String>(), bad)
        assertEquals("the scan sees where the app makes each", coreLoggers.toSet(), found)
    }

    /** The check above finds the package's classes by their imports, one by one: a star import of the package would hide them from it. */
    @Test
    fun theAppImportsThePackagesClassesOneByOne() {
        val star = Regex("""^\s*import\s+com\.markfoundry\.sealedbucket(\.\w+)*\.\*""", RegexOption.MULTILINE)
        val bad = appAndDebugSources().filter { (_, f) -> star.containsMatchIn(lines(f)) }.map { it.first }
        assertEquals("Import the package's classes by name, not with a star (the log check reads the imports):", emptyList<String>(), bad)
    }

    @Test
    fun debugAndReleaseLogsAreSeparatedInTheBuild() {
        val rules = File("proguard-rules.pro").readText()
        assertTrue(Regex("""-assumenosideeffects\s+class\s+android\.util\.Log\s*\{[^}]*\bv\(\.\.\.\)[^}]*\bd\(\.\.\.\)""").containsMatchIn(rules))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(!manifest.contains("android:debuggable"))
        assertTrue(!manifest.contains("android:testOnly"))
        assertTrue(SourceScan.sourceSets("main").none { set -> File(set, "kotlin").walkTopDown().any { it.isFile && it.name.contains("Harness") } })
    }
}
