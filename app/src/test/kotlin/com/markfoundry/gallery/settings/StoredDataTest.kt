package com.markfoundry.gallery.settings

import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.settings.PrivacyReport.Folder
import com.markfoundry.gallery.settings.PrivacyReport.StoreGroup
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design 5.44: "On this phone only" must name everything the app keeps. This reads the app's source for every file
 * or folder it makes in its own storage (`File(<context>.filesDir | noBackupFilesDir | cacheDir, name)` and
 * `SQLiteOpenHelper(context, name, ...)` and `getSharedPreferences(name, ...)`, whose file is `shared_prefs/<name>.xml`, with `const val` names resolved, the cloud package's too) and fails when one is not in
 * [PrivacyReport.stored], so a new store cannot be added without the Privacy page saying so.
 */
class StoredDataTest {
    private val main = File("src/main/kotlin/com/markfoundry/gallery")
    private val inRoot = Regex("""File\(\s*[\w.()]*?\b(filesDir|noBackupFilesDir|cacheDir)\s*,\s*([^)]+?)\s*\)""")
    private val database = Regex("""SQLiteOpenHelper\(\s*[\w.()]+\s*,\s*([A-Za-z_][\w.]*)\s*,""")
    private val preferences = Regex("""getSharedPreferences\(\s*([^,]+?)\s*,""")
    private val constant = Regex("""const val (\w+)\s*=\s*"([\w.\-/]+)"""")

    private fun sources() = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** Every (folder, name) the source makes; a name built at run time ("copy-${n}") keeps its fixed start + "*". */
    private fun made(): Set<Pair<Folder, String>> {
        val files = sources()
        val texts = files.associateWith { it.readText() }
        // Only the app has a Context, so only its code makes a store; a name may still be a constant of the cloud package's
        // (`SegmentCache.ROOT`). The app's own declarations come last, so they win a name both have.
        val known = SourceScan.files().map { it.second }.filterNot { it in texts }.associateWith { it.readText() } + texts
        val constants = known.mapValues { (_, t) -> constant.findAll(t).associate { it.groupValues[1] to it.groupValues[2] } }
        val declaredIn = known.flatMap { (f, t) -> Regex("""(?:class|object) (\w+)""").findAll(t).map { it.groupValues[1] to f } }.toMap()

        /** A literal, or an UPPER_CASE constant (`Owner.NAME` from Owner's file, `NAME` from this file first). */
        fun names(arg: String, file: File): List<String>? {
            if (arg.startsWith("\"")) return listOf(arg.trim('"').let { if ('$' in it) it.substringBefore('$') + "*" else it })
            val name = arg.substringAfterLast('.')
            if (!name.matches(Regex("[A-Z][A-Z0-9_]*"))) return null // worked out by the caller, for example from this list
            val owner = arg.substringBeforeLast('.', "").substringAfterLast('.').ifEmpty { null }
            val home = owner?.let { declaredIn[it] } ?: file
            return constants[home]?.get(name)?.let(::listOf) ?: constants.values.mapNotNull { it[name] }
        }
        val found = HashSet<Pair<Folder, String>>()
        for ((f, text) in texts) {
            for (m in inRoot.findAll(text)) {
                val folder = when (m.groupValues[1]) {
                    "filesDir" -> Folder.FILES
                    "noBackupFilesDir" -> Folder.NO_BACKUP
                    else -> Folder.CACHE
                }
                val arg = m.groupValues[2]
                val resolved = names(arg, f) ?: continue
                assertTrue("${f.name}: cannot work out the file name $arg", resolved.isNotEmpty())
                resolved.forEach { found += folder to it }
            }
            for (m in preferences.findAll(text)) {
                // A preferences name that cannot be worked out would hide a file from this list, so it fails here and is written as a constant.
                val resolved = names(m.groupValues[1], f)
                assertTrue("${f.name}: cannot work out the preferences file name ${m.groupValues[1]} (use a const val)", !resolved.isNullOrEmpty())
                resolved!!.forEach { found += Folder.SHARED_PREFS to "$it.xml" }
            }
            for (m in database.findAll(text)) {
                // A helper given a path of its own (file.path) was found above as the File it opens.
                names(m.groupValues[1], f)?.forEach { found += Folder.DATABASES to it }
            }
        }
        return found
    }

    @Test
    fun everyFileTheAppMakesIsOnThePrivacyPage() {
        val made = made()
        assertTrue(made.size > 10)
        val listed = PrivacyReport.stored.map { it.folder to it.path }.toSet()
        // A file inside a listed folder ("vault/keys.json" in "vault") is that folder's.
        val missing = made.filterNot { (folder, path) -> listed.any { it.first == folder && (it.second == path || path.startsWith(it.second + "/")) } }
        assertTrue("add these to PrivacyReport.stored (design 5.44): $missing", missing.isEmpty())
    }

    @Test
    fun theListNamesTheStoresTheReviewFoundMissing() {
        val paths = PrivacyReport.stored.map { it.path }
        for (p in listOf("library-index.db", "cleanup_index.db", "places/locations.bin", "search_prefs.json", "memories.json", "date_overrides.json", "virtual_albums.json")) {
            assertTrue(p, p in paths)
        }
        // Every entry says what it holds, and each group the page shows has something in it.
        assertTrue(PrivacyReport.stored.all { it.what.isNotBlank() })
        assertEquals(StoreGroup.entries.toSet(), PrivacyReport.stored.map { it.group }.toSet())
        assertEquals(PrivacyReport.stored.size, PrivacyReport.stored.map { it.folder to it.path }.toSet().size)
    }

    @Test
    fun smartSearchKeepsItsModelFilesIndexAndStateInNoBackup() {
        val smart = PrivacyReport.stored.filter { it.group == StoreGroup.SMART_SEARCH }
        // The same paths SmartRuntime writes, so renaming one there fails here.
        val runtime = listOf(
            com.markfoundry.gallery.ml.smart.SmartRuntime.MODELS_DIR,
            com.markfoundry.gallery.ml.smart.SmartRuntime.INDEX_FILE,
            com.markfoundry.gallery.ml.smart.SmartRuntime.STATE_FILE,
        )
        assertEquals(runtime, smart.map { it.path })
        assertTrue(smart.all { it.folder == Folder.NO_BACKUP })
        // Compaction writes the index through a temp file next to it; the paused flag is a DurableJson file.
        assertEquals(listOf(".tmp"), PrivacyReport.companions("smartsearch/index.bin"))
        assertEquals(listOf(".tmp", ".bak"), PrivacyReport.companions("smartsearch/state.json"))
        assertTrue(PrivacyReport.companions("smartsearch/models").isEmpty())
    }

    @Test
    fun sizesCountTheFilesEachStoreKeepsNextToItAndWorkManagerIsInNoBackup() {
        // Review 1225b, P2 13: with minSdk 30 WorkManager keeps its database in no_backup/.
        assertEquals(Folder.NO_BACKUP, PrivacyReport.stored.single { it.path == "androidx.work.workdb" }.folder)
        // DurableJson's temp and moved-aside copies, and SQLite's journal and logs.
        assertEquals(listOf(".tmp", ".bak"), PrivacyReport.companions("settings.json"))
        assertEquals(listOf("-journal", "-wal", "-shm"), PrivacyReport.companions("library-index.db"))
        assertEquals(listOf("-journal", "-wal", "-shm"), PrivacyReport.companions("androidx.work.workdb"))
        assertTrue(PrivacyReport.companions("places/locations.bin").isEmpty())
        // The share links' sealed files are written through a temp file next to them (ShareList, ShareSiteStore), never moved aside.
        assertEquals(listOf(".tmp"), PrivacyReport.companions(com.markfoundry.sealedbucket.backup.cloud.share.ShareList.FILE))
        assertEquals(listOf(".tmp"), PrivacyReport.companions(com.markfoundry.sealedbucket.backup.cloud.share.ShareSiteStore.FILE))
        // The page says so where those files are.
        assertTrue(PrivacyReport.groupNote(StoreGroup.CHOICES)!!.contains(".bak"))
        assertEquals(null, PrivacyReport.groupNote(StoreGroup.VAULT))
    }

    @Test
    fun thePreferencesFilesTheAppMakesAreListedWithTheirXmlNameAndTheOneThatIsNotMadeBySourceIsToo() {
        val listed = PrivacyReport.stored.map { it.folder to it.path }
        // The scroller's hint and the "lift subject" decline share one file (docs/CUTOUT.md), by one name each in their own file.
        assertEquals(Folder.SHARED_PREFS to "grid_hints.xml", listed.single { it.first == Folder.SHARED_PREFS })
        assertEquals("grid_hints", com.markfoundry.gallery.ui.viewer.lift.PrefsLiftAskStore.FILE)
        // Written by the AndroidX profile installer, not by this source, so the scan cannot find it: listed by hand, in files/.
        assertTrue(Folder.FILES to "profileInstalled" in listed)
        assertEquals(listOf(".bak"), PrivacyReport.companions("grid_hints.xml"))
        assertTrue(PrivacyReport.companions("profileInstalled").isEmpty())
    }

    @Test
    fun theScannerSeesAPreferencesFile() {
        val sample = """context.getSharedPreferences(HINT_PREFS, Context.MODE_PRIVATE); app.getSharedPreferences("other_hints",Context.MODE_PRIVATE); x.getSharedPreferences(name(), 0)"""
        assertEquals(listOf("HINT_PREFS", "\"other_hints\"", "name()"), preferences.findAll(sample).map { it.groupValues[1] }.toList())
    }

    @Test
    fun theScannerSeesAStore() {
        val sample = """val f = File(context.applicationContext.filesDir, "new_store.json"); val t = File(app.cacheDir, "tmp-${'$'}{n}")"""
        val hits = inRoot.findAll(sample).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(listOf("filesDir" to "\"new_store.json\"", "cacheDir" to "\"tmp-${'$'}{n}\""), hits)
    }
}
