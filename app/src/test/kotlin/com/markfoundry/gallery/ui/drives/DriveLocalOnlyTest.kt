package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `MediaMetadataRetriever.setDataSource` fetches an http address on its own, with the app's internet permission (model
 * downloads). A drive's tile is a content address from the file picker, and still the address is asked about before each call:
 * the check is in the same function as the call, ahead of it.
 */
class DriveLocalOnlyTest {
    @Test
    fun everySetDataSourceInTheDriveCodeIsAskedAboutInItsOwnFunctionFirst() {
        val offenders = SourceScan.files().filter { it.first.startsWith("ui/drives/") || it.first.startsWith("data/drive/") }.flatMap { (rel, f) ->
            val code = SourceScan.code(f)
            Regex("""setDataSource\(""").findAll(code).mapNotNull { m ->
                val before = code.substring(0, m.range.first)
                val function = before.substring(before.lastIndexOf("fun ").coerceAtLeast(0))
                if ("LocalUris.isLocal(" in function) null else "$rel: ${before.count { it == '\n' } + 1}"
            }.toList()
        }
        assertTrue("setDataSource( with no LocalUris.isLocal( ahead of it in its function:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
