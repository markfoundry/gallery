package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/** The private-folder marks the merge reads come from the app's one store (read from PrivateFoldersStore.kt and BucketLibrary.kt). */
class IndexMergeWiringTest {
    @Test
    fun theScreensMarksAreTheOneStoreOfTheProcess() {
        val store = SourceScan.code(SourceScan.files().first { it.first == "data/PrivateFoldersStore.kt" }.second)
        val of = store.substringAfter("fun of(context: Context)").substringBefore("\n    }\n")
        assertTrue("one store a file in a process: a mark made on one screen is the cloud library's at once", of.contains("shared.computeIfAbsent(file.absolutePath) { at(file) }"))
        val library = SourceScan.code(SourceScan.files().first { it.first == "ui/cloudlib/BucketLibrary.kt" }.second)
        assertTrue(library.contains("val folders = PrivateFoldersStore.of(app)") && library.contains("privateFolder = { folders.flow.value.isMarked(it) }"))
    }
}
