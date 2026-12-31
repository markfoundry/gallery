package com.markfoundry.gallery

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import com.markfoundry.gallery.cloudlib.DrillHarness
import com.markfoundry.gallery.cloudlib.IntegHarness

/**
 * Debug builds only: puts the integration harness's parts in place at every start of the process, before anything opens a session (a restore
 * that goes on after a kill starts in a new process). They read the harness bucket only while its mark is there; otherwise the phone's own.
 * Serves nothing.
 */
class IntegHarnessInit : ContentProvider() {
    override fun onCreate(): Boolean {
        IntegHarness.install()
        // The rebuild drill's doors, while its port file is there (docs/REBUILD_DRILL.md).
        context?.let(DrillHarness::install)
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
