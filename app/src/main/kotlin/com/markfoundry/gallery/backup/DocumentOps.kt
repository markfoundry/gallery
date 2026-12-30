package com.markfoundry.gallery.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.SyncFailedException

/** One file or folder of a provider, by its document id. [size] and [modified] are -1 and 0 when the provider does not say. */
internal class DocChild(val docId: String, val name: String, val mime: String, val size: Long, val modified: Long, val flags: Int) {
    val isDir: Boolean get() = mime == Document.MIME_TYPE_DIR

    /** The provider says this document can be renamed. */
    val canRename: Boolean get() = flags and Document.FLAG_SUPPORTS_RENAME != 0

    /** The provider says this folder takes new files. */
    val canCreate: Boolean get() = flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0
}

/** A stream to a new document, and the call that makes its bytes reach the drive ([sync] throws when they did not). */
internal class DocWriter(val stream: OutputStream, val sync: () -> Unit)

/**
 * The few DocumentsContract calls a backup makes, one to one, with nothing decided here: failures are the raw
 * exceptions of the platform ([SecurityException], [IllegalArgumentException], ...) and [SafBackupTarget] makes sense of
 * them. This is also the seam where a fake provider stands in for a real one in unit tests.
 */
internal interface DocumentOps {
    /** The children of the folder [parentId]. Throws [TargetUnavailable] when the provider gives no answer (no cursor). */
    fun children(parentId: String): List<DocChild>

    /** A new empty document; its id, or null when the provider made none. A taken name is changed by the provider ("name (1)"). */
    fun create(parentId: String, mime: String, name: String): String?

    /** The id after a rename, or null when it did not happen. Call it only when [DocChild.canRename]. */
    fun rename(docId: String, name: String): String?

    fun delete(docId: String): Boolean

    fun openWrite(docId: String): DocWriter?

    fun openRead(docId: String): InputStream?

    /** Name, size and flags of one document now; null when it is not there. */
    fun info(docId: String): DocChild?

    /** The tree answers: the drive is in and the grant works. */
    fun reachable(): Boolean
}

/** [DocumentOps] over the app's content resolver and the grant it holds for [treeUri]. */
internal class ResolverDocumentOps(context: Context, private val treeUri: Uri) : DocumentOps {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val tree = treeUri.toString()

    private fun docUri(docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

    override fun children(parentId: String): List<DocChild> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val cursor = resolver.query(uri, COLUMNS, null, null, null) ?: throw TargetUnavailable("the drive is not there")
        return cursor.use { c ->
            val out = ArrayList<DocChild>()
            while (c.moveToNext()) out += row(c) ?: continue
            out
        }
    }

    private fun row(c: android.database.Cursor): DocChild? {
        val id = c.getString(0) ?: return null
        val name = c.getString(1) ?: return null
        return DocChild(id, name, c.getString(2).orEmpty(), if (c.isNull(3)) -1L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4), if (c.isNull(5)) 0 else c.getInt(5))
    }

    override fun create(parentId: String, mime: String, name: String): String? =
        DocumentsContract.createDocument(resolver, docUri(parentId), mime, name)?.let(DocumentsContract::getDocumentId)

    override fun rename(docId: String, name: String): String? =
        DocumentsContract.renameDocument(resolver, docUri(docId), name)?.let(DocumentsContract::getDocumentId)

    override fun delete(docId: String): Boolean = DocumentsContract.deleteDocument(resolver, docUri(docId))

    override fun openWrite(docId: String): DocWriter? {
        val stream = resolver.openOutputStream(docUri(docId), "wt") ?: return null
        return DocWriter(stream) {
            // Data on the drive before the ledger says so: a pulled cable then costs this file only.
            val file = (stream as? FileOutputStream)?.fd
            try {
                file?.sync()
            } catch (e: SyncFailedException) {
                if (!Syncing.unsupported(e.message)) throw e
            }
        }
    }

    override fun openRead(docId: String): InputStream? = resolver.openInputStream(docUri(docId))

    override fun info(docId: String): DocChild? =
        resolver.query(docUri(docId), COLUMNS, null, null, null)?.use { if (it.moveToFirst()) row(it) else null }

    override fun reachable(): Boolean = DriveSource.isReachable(app, tree)

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}

/** What a failed fsync means. */
internal object Syncing {
    /**
     * A file descriptor that cannot be synced at all (a pipe or socket a provider hands out) fails with EINVAL, whatever
     * is written to it: that is not a lost write. Every other failure (EIO, ENOSPC, a drive pulled) is.
     */
    fun unsupported(message: String?): Boolean = message != null && ("EINVAL" in message || "Invalid argument" in message)
}
