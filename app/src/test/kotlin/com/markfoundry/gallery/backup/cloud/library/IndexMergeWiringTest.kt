package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The private-folder marks the merge reads come from the app's one store (read from PrivateFoldersStore.kt, the phone's PhoneLibrary.kt and the package's LibraryCaches.kt). */
class IndexMergeWiringTest {
    @Test
    fun theScreensMarksAreTheOneStoreOfTheProcess() {
        val store = SourceScan.code(SourceScan.files().first { it.first == "data/PrivateFoldersStore.kt" }.second)
        val of = store.substringAfter("fun of(context: Context)").substringBefore("\n    }\n")
        assertTrue("one store a file in a process: a mark made on one screen is the cloud library's at once", of.contains("shared.computeIfAbsent(file.absolutePath) { at(file) }"))
        // The phone gives the store's marks as its LibraryHost's rule, and the package's engine reads that rule.
        val phone = SourceScan.code(SourceScan.files().first { it.first == "ui/cloudlib/PhoneLibrary.kt" }.second)
        fun count(text: String, what: String) = Regex(Regex.escape(what)).findAll(text).count()
        assertEquals(1, count(phone, "val folders by lazy { PrivateFoldersStore.of(app) }"))
        assertEquals(1, count(phone, "privateFolder = { folders.flow.value.isMarked(it) },"))
        val repository = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/Repository.kt" }.second)
        assertEquals("to the engine", 1, count(repository, "EngineHost.privateFolders(parts.privateFolder),"))
        assertEquals("and to the rows the screens read", 1, count(repository, "privateFolder = parts.privateFolder,"))
    }
}
