package com.markfoundry.gallery.ui.drives

import android.content.Context
import com.markfoundry.gallery.data.drive.DriveGrant
import com.markfoundry.gallery.data.drive.DriveGrants
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.DriveStores
import com.markfoundry.gallery.data.drive.SafGrants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Adding a drive or folder the user just picked: keep the system's permission, then remember it under its name. */
internal object DriveAdd {
    /** False when Android would not keep the permission (the folder is then not added). */
    suspend fun add(context: Context, tree: String): Boolean = withContext(Dispatchers.IO) {
        if (!SafGrants.take(context, tree, write = false)) return@withContext false
        val name = DriveGrants.nameFor(tree, DriveSource.rootName(context, tree))
        DriveStores.grants(context).update { it.add(DriveGrant(tree, name, System.currentTimeMillis())) }
        true
    }
}
