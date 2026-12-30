package com.markfoundry.gallery.ui.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.library.DeviceLink
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.data.PrivateFoldersStore
import com.markfoundry.sealedbucket.backup.cloud.LibraryHost
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit

/**
 * What a visit of the cloud library needs of this phone: the network now, its media library, the backup ledger (asked for at its first question: a
 * screen makes its visit on the main thread), a file's address, the private folders (the one store of the process, so a mark made on one screen is
 * the library's at once) and the saved copies' cap.
 */
fun phoneLibraryHost(context: Context): LibraryHost {
    val app = context.applicationContext
    val folders by lazy { PrivateFoldersStore.of(app) }
    return LibraryHost(
        link = { DeviceLink.now(app) },
        phone = { AndroidRestorePhone(app) },
        ledger = BackupStores.ledgerOnUse(app),
        uriOf = { MediaStoreReader.uriOf(it).toString() },
        privateFolder = { folders.flow.value.isMarked(it) },
        savedCap = CloudCaches.cap(app),
    )
}

/** The phone's own visit: the package's ([com.markfoundry.sealedbucket.backup.cloud.Repository.library]) over the saved choices and secrets, this phone's caches and [phoneLibraryHost]. */
fun phoneLibraryVisit(context: Context): LibraryVisit = CloudSession.phoneRepository(context).library(phoneLibraryHost(context))
