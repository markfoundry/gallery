package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.ContentIds
import com.markfoundry.sealedbucket.backup.cloud.ContentSource
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import kotlinx.coroutines.runBlocking

/**
 * What a backup run reads of the bucket to skip files it holds already (docs/CLOUD_BACKUP.md 13.14): the cloud library's [LibraryIndex] over a
 * read-only session of the run's own ([reader]), so the segments the library saved are not asked for again and only new ones are fetched. Only a list
 * read now ([LibraryIndex.Visit.Done]) is used: offline, on mobile data, a bucket that did not answer or refused, or a Stop, and the run uploads as
 * before. The session is closed once it is read, its keys wiped.
 */
@SealedBucketInternal
class LibraryContents(private val reader: CloudReader, private val index: LibraryIndex, private val log: CoreLog = CoreLog.None) : ContentSource {
    override fun read(): ContentIds? = try {
        when (val v = runBlocking { index.visit(allowMetered = false) }) {
            is LibraryIndex.Visit.Done -> runBlocking { index.contents() }
            else -> {
                log.i(TAG, "read: no list now, ${v.javaClass.simpleName}")
                null
            }
        }
    } catch (e: Exception) {
        log.w(TAG, "read: the list could not be read, ${e.javaClass.simpleName}")
        null
    } finally {
        reader.close()
    }

    override fun close() = reader.close()

    private companion object {
        const val TAG = "LibraryContents"
    }
}
