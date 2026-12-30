package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.sealedbucket.backup.cloud.library.Link

/**
 * The phone's network as the bucket's readers see it ([Link]), read through [DeviceConditions], the one place of the app that reads it
 * (`NetworkOnlyInNetTest`): when asked, no callback, no polling. A screen's visit passes `{ DeviceLink.now(context) }` as its `LibraryHost.link`;
 * the restore's worker does the same.
 */
object DeviceLink {
    fun of(connection: Connection): Link = when (connection) {
        Connection.WIFI -> Link.UNMETERED
        Connection.MOBILE -> Link.METERED
        Connection.NONE -> Link.NONE
    }

    fun now(context: Context): Link = of(DeviceConditions.connection(context.applicationContext))
}
