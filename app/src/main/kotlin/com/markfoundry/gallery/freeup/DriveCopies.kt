package com.markfoundry.gallery.freeup

import android.content.Context
import android.net.Uri
import com.markfoundry.gallery.backup.SafBackupTarget
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.SafGrants

/**
 * The phone's [DriveCopyReader] for a destination: a new [SafBackupTarget] for each session, the grant and the drive asked each time.
 * The design's cache drop before a read (`posix_fadvise` with `POSIX_FADV_DONTNEED`) is not in Android's public API, so none is
 * asked: a read may come from the phone's cache of the stick (docs/FREE_UP_SPACE.md, "Not verified"), which the 30-day age rule
 * makes unlikely for a copy written long ago.
 */
object DriveCopies {
    fun reader(context: Context, destination: FreeUpDestination): DriveCopyReader {
        val app = context.applicationContext
        val tree = destination.treeUri
        return DriveCopyReader(
            target = SafBackupTarget(app, Uri.parse(tree)),
            destination = destination,
            reachable = { SafGrants.canWrite(app, tree) && DriveSource.isReachable(app, tree) },
        )
    }
}
