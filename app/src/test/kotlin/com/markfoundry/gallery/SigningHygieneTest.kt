package com.markfoundry.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Play upload key stays out of the repository, and the store version has one home.
 *
 * - `.gitignore` names every kind of key file and `keystore.properties`; no key file sits anywhere in the tree; no text file holds a
 *   private-key block or a literal store or key password (the words in this file are built from pieces so it does not match itself).
 * - `app/build.gradle.kts` reads the key from `keystore.properties` only, refuses `bundleRelease` without it (`requireUploadKey`) and
 *   takes the version from `gradle.properties`.
 * - `tools/play/make-upload-key.sh` passes the password to keytool through the environment, never as an argument (`ps` shows arguments).
 *
 * What these tests cannot show (that `bundleRelease` really stops, that the bundle is signed with the key) is run by
 * `tools/play/verify-release.sh`.
 */
class SigningHygieneTest {
    private val repo = File("..").canonicalFile
    private val skipDirs = setOf(".git", "build", ".gradle", ".idea", "tmp", "node_modules")
    private val textExtensions = setOf("kt", "kts", "java", "xml", "md", "txt", "properties", "sh", "py", "yml", "yaml", "json", "html", "pro", "gradle")

    private val privateKeyBlock = Regex("-----BEGIN " + "(RSA |EC |DSA |OPENSSH |ENCRYPTED |PGP )?PRIVATE KEY")
    private val passwordWord = "(store|key)" + "Pass" + "word"

    /** Code: a quoted literal that is not a template. Everything else (properties, scripts, docs): any value that is not a placeholder. */
    private val literalInCode = Regex("(?i)$passwordWord\\s*[=:]\\s*[\"'][^\"'\$\\s]")
    private val literalElsewhere = Regex("(?i)$passwordWord\\s*[=:]\\s*[^\\s\"'\$%<{(]")

    private fun tree(): Sequence<File> = repo.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile }

    private fun literalPassword(file: File, text: String): Boolean =
        if (file.extension in setOf("kt", "kts", "java", "gradle")) literalInCode.containsMatchIn(text) else literalElsewhere.containsMatchIn(text)

    @Test
    fun gitignoreNamesEveryKindOfKeyFile() {
        val ignored = File(repo, ".gitignore").readLines().map { it.trim() }
        for (pattern in listOf("keystore.properties", "*.jks", "*.keystore", "*.p12", "*.pfx")) {
            assertTrue("$pattern must be in .gitignore", pattern in ignored)
        }
    }

    @Test
    fun noKeyFileIsInTheTree() {
        val keyFiles = tree().filter { it.extension.lowercase() in setOf("jks", "keystore", "p12", "pfx", "pem", "key") }.map { it.relativeTo(repo).path }.toList()
        assertEquals("key material in the working tree", emptyList<String>(), keyFiles)
    }

    @Test
    fun noTextFileHoldsAPrivateKeyOrALiteralPassword() {
        val hits = tree()
            .filter { it.extension in textExtensions && it.name != "keystore.properties" && it.length() < 2_000_000 }
            .mapNotNull { f ->
                val text = f.readText()
                when {
                    privateKeyBlock.containsMatchIn(text) -> "${f.relativeTo(repo).path}: a private key block"
                    literalPassword(f, text) -> "${f.relativeTo(repo).path}: a literal store or key password"
                    else -> null
                }
            }.toList()
        assertEquals("secrets in the tree (keystore.properties is the only file that may hold them, and it is gitignored)", emptyList<String>(), hits)
    }

    @Test
    fun keystorePropertiesIsNotTrackedByGit() {
        if (!File(repo, ".git").exists()) return
        val tracked = runCatching {
            ProcessBuilder("git", "-C", repo.path, "ls-files", "keystore.properties").redirectErrorStream(true).start()
                .let { p -> p.inputStream.bufferedReader().readText().also { p.waitFor() } }
        }.getOrNull() ?: return
        assertEquals("keystore.properties is tracked by git", "", tracked.trim())
    }

    @Test
    fun theScannerSeesWhatItShould() {
        val kt = File("x.kts")
        assertTrue(literalPassword(kt, "storePass" + "word = \"abc123\""))
        assertFalse(literalPassword(kt, "storePass" + "word = uploadKey.getProperty(\"storePass" + "word\")"))
        assertFalse(literalPassword(kt, "keyPass" + "word = \"\$typed\""))
        val props = File("keystore.properties")
        assertTrue(literalPassword(props, "keyPass" + "word=hunter22"))
        assertFalse(literalPassword(props, "keyPass" + "word=<typed by you>"))
        assertFalse(literalPassword(File("x.sh"), "printf 'storePass" + "word=%s\\n' \"\$escaped\""))
        assertTrue(privateKeyBlock.containsMatchIn("-----BEGIN " + "RSA PRIVATE KEY-----"))
        assertFalse(privateKeyBlock.containsMatchIn("-----BEGIN " + "CERTIFICATE-----"))
    }

    private val gradleFile = File("build.gradle.kts").readText()

    @Test
    fun releaseSignsWithTheUploadKeyOnlyFromKeystoreProperties() {
        assertTrue(gradleFile.contains("""rootProject.file("keystore.properties")"""))
        assertTrue("the upload signing config is read from the properties file", gradleFile.contains("""signingConfigs.create("upload")"""))
        assertTrue(gradleFile.contains("""getProperty("storePassword")"""))
    }

    @Test
    fun bundleReleaseStopsWithoutTheKeyAndIsHookedBeforeTheBuild() {
        assertTrue(gradleFile.contains("""tasks.register("requireUploadKey")"""))
        assertTrue("it fails the bundle", gradleFile.contains("""hasTask(":app:bundleRelease")"""))
        assertTrue("it runs before every release task", gradleFile.contains("""it.name == "preReleaseBuild"""") && gradleFile.contains("dependsOn(requireUploadKey)"))
        assertTrue("the inspection-only escape hatch is named in the message", gradleFile.contains("play.localBundle"))
    }

    @Test
    fun theVersionComesFromGradleProperties() {
        val props = File("../gradle.properties").readLines().filter { "=" in it && !it.trimStart().startsWith("#") }.associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
        val code = props["appVersionCode"]?.toIntOrNull()
        assertNotNull("appVersionCode in gradle.properties", code)
        assertTrue("a version code starts at 1", code!! >= 1)
        val name = props["appVersionName"]
        assertNotNull("appVersionName in gradle.properties", name)
        assertTrue(name!!, Regex("""\d+\.\d+\.\d+(-[0-9A-Za-z.]+)?""").matches(name))
        assertFalse("versionCode must not be a literal in build.gradle.kts", Regex("""versionCode\s*=\s*\d""").containsMatchIn(gradleFile))
        assertFalse("versionName must not be a literal in build.gradle.kts", Regex("""versionName\s*=\s*"""").containsMatchIn(gradleFile))
    }

    @Test
    fun theKeyScriptNeverPutsAPasswordInAnArgument() {
        val script = File("../tools/play/make-upload-key.sh")
        assertTrue(script.isFile)
        val text = script.readText()
        assertTrue(text.contains("-storepass:env"))
        assertFalse("a password as an argument shows in ps", Regex("""-(store|key)pass\s+[^:\s]""").containsMatchIn(text))
        assertFalse("never trace a script that handles a password", Regex("""(?m)^\s*set\s+-\w*x""").containsMatchIn(text))
        assertTrue("mode 600 for both files", text.contains("chmod 600 \"\$store\"") && text.contains("chmod 600 \"\$props\""))
        assertTrue("refuses to overwrite", text.contains("already exists"))
    }
}
