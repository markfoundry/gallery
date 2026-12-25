package com.markfoundry.gallery.backup

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import com.markfoundry.gallery.data.drive.DriveSource
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.gallery.domain.BackupLayout
import com.markfoundry.gallery.domain.FormatSupport
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * A folder or drive the user picked, written through DocumentsContract with the grant the app holds for the tree. A
 * file is created under a temporary name, written, synced and renamed, so a half-written file never has a photo's name.
 *
 * Failures are told apart: a drive that is gone (no answer, grant taken back) is [TargetUnavailable], a full one is
 * [TargetFull], and anything else is a plain [IOException] for that one file.
 *
 * Android cannot set a modified time through DocumentsContract, so [keepsModifiedTime] is false and the engine
 * recognises a file already there by its name and size.
 */
class SafBackupTarget(context: Context, private val treeUri: Uri) : BackupTarget {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val tree = treeUri.toString()
    private val rootId = DocumentsContract.getTreeDocumentId(treeUri)
    private val dirIds = HashMap<String, String>()

    override val id: String = BackupTargetIds.saf(tree)
    override val keepsModifiedTime: Boolean = false

    private class Child(val docId: String, val name: String, val mime: String, val size: Long, val modified: Long) {
        val isDir: Boolean get() = mime == Document.MIME_TYPE_DIR
    }

    private fun docUri(docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

    /** An IOException as the engine should see it: full, gone, or just this file. */
    private fun translate(e: IOException): IOException {
        if (e is TargetUnavailable || e is TargetFull) return e
        val text = e.message.orEmpty()
        return when {
            "ENOSPC" in text || "No space left" in text -> TargetFull("the drive is full", e)
            !DriveSource.isReachable(app, tree) -> TargetUnavailable("the drive went away", e)
            else -> e
        }
    }

    /** A failure with no exception of its own (a null where a Uri was due): a lost drive, or this file. */
    private fun failed(what: String): IOException =
        if (DriveSource.isReachable(app, tree)) IOException(what) else TargetUnavailable("the drive went away: $what")

    private fun <T> guarded(what: String, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw TargetUnavailable("access to the drive was taken back", e)
    } catch (e: IOException) {
        throw translate(e)
    } catch (e: IllegalArgumentException) {
        throw TargetUnavailable("the drive did not answer ($what)", e)
    } catch (e: IllegalStateException) {
        throw TargetUnavailable("the drive did not answer ($what)", e)
    }

    private fun children(docId: String): List<Child> = guarded("list") {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val cursor = resolver.query(uri, COLUMNS, null, null, null) ?: throw TargetUnavailable("the drive is not there")
        cursor.use { c ->
            val out = ArrayList<Child>()
            while (c.moveToNext()) {
                val childId = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                out += Child(childId, name, c.getString(2).orEmpty(), if (c.isNull(3)) 0L else c.getLong(3), if (c.isNull(4)) 0L else c.getLong(4))
            }
            out
        }
    }

    /** The document id of [dir] under the root, made when [create] is true; null when it is not there and not made. */
    private fun resolveDir(dir: List<String>, create: Boolean): String? {
        var id = rootId
        var path = ""
        for (segment in dir) {
            path = if (path.isEmpty()) segment else "$path/$segment"
            id = dirIds[path] ?: run {
                val found = children(id).firstOrNull { it.isDir && it.name.equals(segment, ignoreCase = true) }?.docId
                val made = found ?: if (create) makeDir(id, segment) else return null
                dirIds[path] = made
                made
            }
        }
        return id
    }

    private fun makeDir(parent: String, name: String): String {
        val uri = guarded("make folder") { DocumentsContract.createDocument(resolver, docUri(parent), Document.MIME_TYPE_DIR, name) }
            ?: throw failed("could not make the folder $name")
        return DocumentsContract.getDocumentId(uri)
    }

    /**
     * The room left on the destination's volume. The provider's roots table says it, but Android shows it to the
     * system's own file picker only (a third-party app gets a SecurityException), so it is read from the volume
     * itself: the storage manager names the volume the tree is on, and the volume's folder tells its free space.
     * Null when the volume cannot be found (the provider is not the external storage one, or the drive is not mounted).
     */
    override fun freeBytes(): Long? {
        val volumeId = TreeIds.rootIdOf(tree) ?: return null
        return try {
            val manager = app.getSystemService(StorageManager::class.java) ?: return null
            val volume = manager.storageVolumes.firstOrNull { TreeIds.isVolume(volumeId, it.isPrimary, it.uuid) } ?: return null
            val dir = volume.directory ?: return null
            StatFs(dir.path).availableBytes
        } catch (e: Exception) {
            Log.w(TAG, "freeBytes: could not read how much room is left", e)
            null
        }
    }

    override fun list(dir: List<String>): List<TargetEntry> {
        val id = resolveDir(dir, create = false) ?: return emptyList()
        return children(id).map { TargetEntry(it.name, it.size, it.modified, it.isDir) }
    }

    override fun startFile(dir: List<String>, tempName: String): TargetFile {
        val parent = resolveDir(dir, create = true) ?: throw failed("no folder")
        // Octet-stream, so the provider keeps the name as it is (a typed name gets an extension added by some providers).
        val uri = guarded("create file") { DocumentsContract.createDocument(resolver, docUri(parent), "application/octet-stream", tempName) }
            ?: throw failed("could not create $tempName")
        val stream = try {
            guarded("open file") { resolver.openOutputStream(uri, "wt") }
        } catch (e: IOException) {
            quietDelete(uri)
            throw e
        } ?: run {
            quietDelete(uri)
            throw failed("could not open $tempName")
        }
        return SafFile(uri, parent, stream)
    }

    override fun delete(dir: List<String>, name: String): Boolean {
        // Safety belt: only partial files of ours are ever removed.
        if (!BackupLayout.isTemp(name)) return false
        val id = resolveDir(dir, create = false) ?: return false
        val child = children(id).firstOrNull { it.name == name && !it.isDir } ?: return false
        return quietDelete(docUri(child.docId))
    }

    private fun quietDelete(uri: Uri): Boolean = try {
        DocumentsContract.deleteDocument(resolver, uri)
    } catch (e: Exception) {
        Log.w(TAG, "quietDelete: could not remove a partial file", e)
        false
    }

    private fun displayName(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun sizeOf(uri: Uri): Long? = try {
        resolver.query(uri, arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    } catch (e: Exception) {
        null
    }

    private inner class SafFile(private val uri: Uri, private val parent: String, stream: OutputStream) : TargetFile {
        private val raw = stream
        private var closed = false

        override val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = io { raw.write(b) }

            override fun write(b: ByteArray, off: Int, len: Int) = io { raw.write(b, off, len) }

            override fun flush() = io { raw.flush() }

            private inline fun io(block: () -> Unit) = try {
                block()
            } catch (e: IOException) {
                throw translate(e)
            }
        }

        override fun finish(): Long {
            close()
            return sizeOf(uri) ?: throw failed("could not read the size of the copy")
        }

        private fun close() {
            if (closed) return
            closed = true
            try {
                // Data on the drive before the ledger says so: a pulled cable then costs this file only.
                (raw as? FileOutputStream)?.let { runCatching { it.fd.sync() } }
                raw.close()
            } catch (e: IOException) {
                throw translate(e)
            }
        }

        override fun commit(name: String, modifiedMs: Long) {
            val renamed = try {
                DocumentsContract.renameDocument(resolver, uri, name)
            } catch (e: Exception) {
                null
            }
            if (renamed != null) {
                val actual = displayName(renamed)
                if (actual == name) return
                quietDelete(renamed)
                throw IOException("the drive named the file $actual instead of $name")
            }
            copyUnder(name)
        }

        /** The drive cannot rename: a second copy under the real name, then the temporary one goes. */
        private fun copyUnder(name: String) {
            val mime = FormatSupport.mimeOf(null, name).ifEmpty { "application/octet-stream" }
            val made = guarded("create file") { DocumentsContract.createDocument(resolver, docUri(parent), mime, name) } ?: throw failed("could not create $name")
            try {
                val input = resolver.openInputStream(uri) ?: throw IOException("could not read the copy back")
                val out = resolver.openOutputStream(made, "wt") ?: throw IOException("could not open $name")
                input.use { i -> out.use { o -> i.copyTo(o, 256 * 1024) } }
                if (displayName(made) != name) throw IOException("the drive named the file differently")
            } catch (e: IOException) {
                quietDelete(made)
                throw translate(e)
            }
            quietDelete(uri)
        }

        override fun discard() {
            runCatching { close() }
            quietDelete(uri)
        }
    }

    private companion object {
        const val TAG = "SafBackupTarget"
        val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    }
}
