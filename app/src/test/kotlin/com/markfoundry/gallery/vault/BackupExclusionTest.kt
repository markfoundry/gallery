package com.markfoundry.gallery.vault

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * The vault must never leave the phone through Android backup or device-to-device transfer. Its files sit
 * in noBackupFilesDir (never backed up) and the rules exclude every domain anyway, including
 * `device-transfer`, which `allowBackup="false"` does not stop on Android 12+.
 */
class BackupExclusionTest {
    private val domains = setOf("root", "file", "database", "sharedpref", "external")

    private fun xml(path: String): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path)).documentElement

    private fun Element.excludes(): Set<String> {
        val nodes = getElementsByTagName("exclude")
        return (0 until nodes.length).map { (nodes.item(it) as Element).getAttribute("domain") }.toSet()
    }

    private fun Element.child(tag: String): Element = getElementsByTagName(tag).item(0) as Element

    @Test
    fun cloudBackupAndDeviceTransferExcludeEveryDomain() {
        val rules = xml("src/main/res/xml/data_extraction_rules.xml")
        assertEquals(domains, rules.child("cloud-backup").excludes())
        assertEquals(domains, rules.child("device-transfer").excludes())
        assertEquals(0, rules.getElementsByTagName("include").length)
    }

    @Test
    fun legacyFullBackupExcludesEveryDomain() {
        val rules = xml("src/main/res/xml/backup_rules.xml")
        assertEquals(domains, rules.excludes())
        assertEquals(0, rules.getElementsByTagName("include").length)
    }

    @Test
    fun theManifestUsesBothRuleFilesAndNoBackup() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        assertTrue(manifest.contains("""android:fullBackupContent="@xml/backup_rules""""))
    }

    @Test
    fun theCloudKeyTheIndexJournalAndTheStateLiveInTheNoBackupFolderAndNothingSharesThem() {
        val stores = File("src/main/kotlin/com/markfoundry/gallery/backup/cloud/CloudStores.kt").readText()
        // The files the app itself opens that hold or belong to a key are made in noBackupFilesDir; only the choices (no key, no code) are in
        // filesDir. The index journal is the package's alone now (RepoFiles.JOURNAL under the folder below; RepoFilesTest pins the name).
        for (name in listOf("fun secrets(", "fun state(")) {
            val body = stores.substringAfter(name).substringBefore("\n")
            assertTrue("$name is not in noBackupFilesDir: $body", "noBackupFilesDir" in body && "filesDir," !in body.replace("noBackupFilesDir", ""))
        }
        assertTrue(stores.contains("File(context.applicationContext.filesDir, \"cloud.json\")"))
        // A run's journal and state are made by the package's Repository under the folder the app gives it to keep its files in.
        assertEquals(1, Regex(Regex.escape("repository({ CloudStores.config(app).flow.value }, app.noBackupFilesDir, app.cacheDir,")).findAll(stores).count())
        // And a setup keeps the secrets in that same folder.
        assertEquals(1, Regex(Regex.escape("BucketSetup(Host(app.noBackupFilesDir, app.cacheDir,")).findAll(stores).count())
        // Neither folder is a backed-up domain: every one is excluded above, and the provider shares none of them.
        val paths = File("src/main/res/xml/file_paths.xml").readText()
        assertTrue(!paths.contains("cloud") && !paths.contains("no_backup"))
    }

    @Test
    fun theVaultLivesInTheNoBackupFolderAndNothingSharesItThroughTheFileProvider() {
        val holder = File("src/main/kotlin/com/markfoundry/gallery/vault/android/VaultHolder.kt").readText()
        assertTrue(holder.contains("""File(app.noBackupFilesDir, "vault")"""))
        val paths = File("src/main/res/xml/file_paths.xml").readText()
        assertTrue(!paths.contains("no_backup") && !paths.contains("vault") && !paths.contains("files-path"))
    }
}
