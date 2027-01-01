package com.markfoundry.gallery.cloudlib

import android.content.Context
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import java.io.File

/** Where the phone's restore queue is, for the harnesses that read or remove it directly. The app's own code goes through the restore job. */
fun RestoreScheduler.queueFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, RestoreQueueFile.FILE_NAME)
