package com.markfoundry.gallery.backup

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.data.drive.TreeIds
import com.markfoundry.sealedbucket.domain.BackupLayout
import com.markfoundry.gallery.domain.FormatSupport
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.CommitInterrupted
import com.markfoundry.sealedbucket.backup.TargetEntry
import com.markfoundry.sealedbucket.backup.TargetFile
import com.markfoundry.sealedbucket.backup.TargetFileTooBig
import com.markfoundry.sealedbucket.backup.TargetFull
import com.markfoundry.sealedbucket.backup.TargetReadOnly
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32

/**
 * A folder or drive the user picked, written through DocumentsContract with the grant the app holds for the tree. The
 * copies go into a folder of their own, [BackupLayout.FOLDER], under the picked one, and that folder holds a
 * [BackupLayout.NOMEDIA] file: without it a card's or the phone's own storage would index every copy, and the library
 * would show each photo twice. A file is created under a temporary name, written, synced, read back and renamed, so a
 * half-written file never has a photo's name.
 *
 * Failures are told apart: a drive that is gone (no answer, grant taken back) is [TargetUnavailable], a full one is
 * [TargetFull], a write-protected one is [TargetReadOnly], a file the drive refuses for its size is [TargetFileTooBig],
 * and anything else is a plain [IOException] for that one file.
 *
 * Android cannot set a modified time through DocumentsContract, so [keepsModifiedTime] is false and the engine
 * recognises a file already there by its name and size.
 */
class SafBackupTarget internal constructor(
    private val ops: DocumentOps,
    private val tree: String,
    private val rootId: String,
    private val free: () -> Long?,
) : BackupTarget {
    constructor(context: Context, treeUri: Uri) : this(
        ResolverDocumentOps(context, treeUri),
        treeUri.toString(),
        DocumentsContract.getTreeDocumentId(treeUri),
        { freeBytesOf(context.applicationContext, treeUri.toString()) },
    )

    /** The one buffer a second copy is read through, however many are made. */
    private val copyBuffer: ByteArray by lazy { ByteArray(CHUNK) }

    private val dirIds = HashMap<String, String>()
    private var noMediaMade = false

    override val id: String = BackupTargetIds.saf(tree)
    override val keepsModifiedTime: Boolean = false

    /** An IOException as the engine should see it: full, gone, write-protected, too big for the drive, or just this file. */
    private fun translate(e: IOException): IOException {
        if (e is TargetUnavailable || e is TargetFull || e is TargetReadOnly || e is TargetFileTooBig || e is CommitInterrupted) return e
        return classify(e) ?: if (!ops.reachable()) TargetUnavailable("the drive went away", e) else e
    }

    /**
     * What the words of a failure and of everything under it say (the external storage provider wraps the errno in an
     * IllegalStateException: "Failed to touch ...: java.io.IOException: Read-only file system"); null when they say nothing.
     */
    private fun classify(e: Throwable): IOException? {
        val text = generateSequence(e) { it.cause }.take(CAUSES).mapNotNull { it.message }.joinToString(" | ")
        return when {
            "ENOSPC" in text || "No space left" in text || "EDQUOT" in text -> TargetFull("the drive is full", e)
            "EFBIG" in text || "File too large" in text -> TargetFileTooBig("the file is too big for the drive", e)
            "EROFS" in text || "Read-only file system" in text -> TargetReadOnly("the drive is write-protected", e)
            else -> null
        }
    }

    /** A failure with no exception of its own (a null where an id was due): a lost drive, or this file. */
    private fun failed(what: String): IOException =
        if (ops.reachable()) IOException(what) else TargetUnavailable("the drive went away: $what")

    private fun <T> guarded(what: String, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw TargetUnavailable("access to the drive was taken back", e)
    } catch (e: IOException) {
        throw translate(e)
    } catch (e: RuntimeException) {
        // A provider that fails oddly (a bad id, an operation it lacks, a crash inside it) is gone only if it stops
        // answering; one that still answers has failed this file, and the run goes on with the next.
        if (e !is IllegalArgumentException && e !is IllegalStateException && e !is UnsupportedOperationException && e !is NullPointerException) throw e
        classify(e)?.let { throw it }
        throw if (ops.reachable()) IOException("the drive failed ($what): ${e.javaClass.simpleName}", e) else TargetUnavailable("the drive did not answer ($what)", e)
    }

    private fun children(docId: String): List<DocChild> = guarded("list") { ops.children(docId) }

    /**
     * The folder called [segment] inside [parent]: an existing one (case ignored), else the first free name of
     * "segment", "segment (1)", ... A file already named [segment] is not a folder, so the same alternative is found
     * next run, not a new one each time.
     */
    private fun folderIn(parent: String, segment: String, create: Boolean): String? {
        val kids = children(parent)
        var n = 0
        while (true) {
            val name = if (n == 0) segment else "$segment ($n)"
            val same = kids.filter { it.name.equals(name, ignoreCase = true) }
            same.firstOrNull { it.isDir }?.let { return it.docId }
            if (same.isEmpty()) return if (create) makeDir(parent, name) else null
            n++
        }
    }

    /** The document id of [dir] under the root, made when [create] is true; null when it is not there and not made. */
    private fun resolveDir(dir: List<String>, create: Boolean): String? {
        var id = rootId
        var path = ""
        for (segment in dir) {
            path = if (path.isEmpty()) segment else "$path/$segment"
            id = dirIds[path.lowercase()] ?: run {
                val found = folderIn(id, segment, create) ?: return null
                dirIds[path.lowercase()] = found
                found
            }
        }
        return id
    }

    /** A new folder called exactly [name]: one the provider named differently would be looked for again, and made again, every run. */
    private fun makeDir(parent: String, name: String): String {
        val id = guarded("make folder") { ops.create(parent, Document.MIME_TYPE_DIR, name) } ?: throw failed("could not make a folder")
        if (infoOf(id)?.name != name) {
            quietDelete(id)
            throw IOException("the drive named the folder differently")
        }
        return id
    }

    /** The marker file, made with exactly its name: ".nomedia.txt" keeps nothing out of the library. */
    private fun makeNoMedia(folder: String): Boolean {
        val id = guarded("create .nomedia") { ops.create(folder, "application/octet-stream", BackupLayout.NOMEDIA) } ?: return false
        if (infoOf(id)?.name == BackupLayout.NOMEDIA) return true
        quietDelete(id)
        return false
    }

    /** The backup's folder, with the file that keeps its copies out of the library. Made at the first write. */
    private fun backupFolder(): String {
        val folder = resolveDir(BASE, create = true) ?: throw failed("no folder")
        if (!noMediaMade) {
            val has = children(folder).any { it.name.equals(BackupLayout.NOMEDIA, ignoreCase = true) && !it.isDir }
            val made = has || makeNoMedia(folder)
            // On the phone or a card the media scanner would index each copy: no .nomedia, no backup. A provider that is
            // not the external storage one (a cloud app) has no scanner to keep out.
            if (!made && TreeIds.authority(tree) == TreeIds.EXTERNAL_STORAGE) throw failed("could not make the $BASE_NAME folder safe from the library")
            noMediaMade = true
        }
        return folder
    }

    /**
     * A write-protected card: the storage provider does not mark its folders as taking new files, and every attempt then
     * fails the same way. Said once here, so the run ends as read-only instead of failing each file. Other providers do not
     * all report this flag, so they are judged by what a write says.
     */
    override fun preflight() {
        if (TreeIds.authority(tree) != TreeIds.EXTERNAL_STORAGE) return
        val root = guarded("check the drive") { ops.info(rootId) } ?: return
        if (root.isDir && !root.canCreate) throw TargetReadOnly("the drive takes no new files")
    }

    override fun freeBytes(): Long? = free()

    override fun list(dir: List<String>): List<TargetEntry> {
        val id = resolveDir(BASE + dir, create = false) ?: return emptyList()
        return children(id).map { TargetEntry(it.name, it.size, it.modified, it.isDir, it.docId) }
    }

    override fun open(dir: List<String>, entry: TargetEntry): InputStream? {
        entry.ref?.let { docId -> return guarded("open copy") { ops.openRead(docId) } }
        val id = resolveDir(BASE + dir, create = false) ?: return null
        val child = children(id).firstOrNull { it.name == entry.name && !it.isDir } ?: return null
        return guarded("open copy") { ops.openRead(child.docId) }
    }

    override fun startFile(dir: List<String>, tempName: String): TargetFile {
        backupFolder()
        val parent = resolveDir(BASE + dir, create = true) ?: throw failed("no folder")
        // Octet-stream, so the provider keeps the name as it is (a typed name gets an extension added by some providers).
        val docId = guarded("create file") { ops.create(parent, "application/octet-stream", tempName) } ?: throw failed("could not create a file")
        val writer = try {
            guarded("open file") { ops.openWrite(docId) }
        } catch (e: IOException) {
            quietDelete(docId)
            throw e
        } ?: run {
            quietDelete(docId)
            throw failed("could not open a file")
        }
        return SafFile(docId, parent, writer)
    }

    override fun delete(dir: List<String>, name: String): Boolean {
        // Safety belt: only partial files of ours are ever removed.
        if (!BackupLayout.isTemp(name)) return false
        val id = resolveDir(BASE + dir, create = false) ?: return false
        val child = children(id).firstOrNull { it.name == name && !it.isDir } ?: return false
        return quietDelete(child.docId)
    }

    private fun quietDelete(docId: String): Boolean = try {
        ops.delete(docId)
    } catch (e: Exception) {
        Log.w(TAG, "quietDelete: could not remove a partial file (${e.javaClass.simpleName})")
        false
    }

    private fun infoOf(docId: String): DocChild? = try {
        ops.info(docId)
    } catch (e: Exception) {
        null
    }

    private inner class SafFile(private var docId: String, private val parent: String, private val writer: DocWriter) : TargetFile {
        private var closed = false
        private var stopWhen: () -> Boolean = { false }

        override fun interruptWhen(stop: () -> Boolean) {
            stopWhen = stop
        }

        override val output = object : java.io.OutputStream() {
            override fun write(b: Int) = io { writer.stream.write(b) }

            override fun write(b: ByteArray, off: Int, len: Int) = io { writer.stream.write(b, off, len) }

            override fun flush() = io { writer.stream.flush() }

            private inline fun io(block: () -> Unit) = try {
                block()
            } catch (e: IOException) {
                throw translate(e)
            }
        }

        override fun finish(): Long {
            close()
            val size = infoOf(docId)?.size?.takeIf { it >= 0 } ?: throw failed("could not read the size of the copy")
            return size
        }

        /** Syncs, then closes. A sync that fails fails the file: the bytes may not have reached the drive. */
        private fun close() {
            if (closed) return
            closed = true
            try {
                writer.sync()
            } catch (e: IOException) {
                runCatching { writer.stream.close() }
                throw translate(e)
            }
            try {
                writer.stream.close()
            } catch (e: IOException) {
                throw translate(e)
            }
        }

        override fun readBack(): InputStream? = guarded("read back") { ops.openRead(docId) }

        override fun commit(name: String, modifiedMs: Long) {
            val info = infoOf(docId) ?: throw failed("the copy is gone")
            if (!info.canRename) {
                // Only a provider that says it cannot rename gets the second copy. One that can and failed has failed this file.
                copyUnder(name, info.size)
                return
            }
            val renamed = guarded("rename") { ops.rename(docId, name) } ?: throw failed("the drive did not rename the copy")
            docId = renamed
            val actual = infoOf(renamed)?.name
            if (actual == name) return
            quietDelete(renamed)
            throw IOException("the drive named the file ${if (actual == null) "differently" else "something else"} instead of $name")
        }

        /**
         * The drive cannot rename: the finished file is copied under its real name and that copy is checked (name, size
         * and a checksum read back) before the temporary one goes. A copy that does not check out is deleted, so a short
         * file never stays under a photo's name; a kill in the middle is the one case that can leave one, which the next
         * run does not take for the original (its size differs) and so never overwrites.
         */
        private fun copyUnder(name: String, size: Long) {
            val mime = FormatSupport.mimeOf(null, name).ifEmpty { "application/octet-stream" }
            val made = guarded("create file") { ops.create(parent, mime, name) } ?: throw failed("could not create the file")
            // Only a new, empty file of exactly this name is written to ("wt" empties it first): a provider that hands back
            // a file that was there already must not lose it. One that cannot be looked at is left alone too.
            val fresh = infoOf(made)
            if (fresh == null || fresh.name != name || fresh.size != 0L) {
                if (fresh != null && fresh.size == 0L) quietDelete(made)
                throw IOException("the drive did not make a new, empty file called the photo's name")
            }
            try {
                val input = guarded("read the copy") { ops.openRead(docId) } ?: throw IOException("could not read the copy back")
                val out = guarded("open the file") { ops.openWrite(made) } ?: throw IOException("could not open the file")
                val written = CRC32()
                var total = 0L
                input.use { i ->
                    val buffer = copyBuffer
                    try {
                        while (true) {
                            if (stopWhen()) throw CommitInterrupted()
                            val n = i.read(buffer)
                            if (n < 0) break
                            out.stream.write(buffer, 0, n)
                            written.update(buffer, 0, n)
                            total += n
                        }
                        out.sync()
                    } finally {
                        out.stream.close()
                    }
                }
                val second = infoOf(made)
                if (second == null || second.name != name) throw IOException("the drive named the file differently")
                if ((size >= 0 && total != size) || second.size != total) throw IOException("the second copy has the wrong size")
                val check = CRC32()
                (guarded("read the second copy") { ops.openRead(made) } ?: throw IOException("could not read the second copy")).use { i ->
                    val buffer = copyBuffer
                    while (true) {
                        if (stopWhen()) throw CommitInterrupted()
                        val n = i.read(buffer)
                        if (n < 0) break
                        check.update(buffer, 0, n)
                    }
                }
                if (check.value != written.value) throw IOException("the second copy does not match")
            } catch (e: IOException) {
                quietDelete(made)
                throw translate(e)
            }
            quietDelete(docId)
            docId = made
        }

        override fun discard() {
            runCatching { close() }
            quietDelete(docId)
        }
    }

    internal companion object {
        const val TAG = "SafBackupTarget"
        const val BASE_NAME = BackupLayout.FOLDER
        val BASE = listOf(BackupLayout.FOLDER)
        private const val CHUNK = 256 * 1024
        private const val CAUSES = 6

        /**
         * The room left on the destination's volume. The provider's roots table says it, but Android shows it to the
         * system's own file picker only (a third-party app gets a SecurityException), so it is read from the volume
         * itself: the storage manager names the volume the tree is on, and the volume's folder tells its free space.
         * Null when the volume cannot be found (the provider is not the external storage one, or the drive is not mounted).
         */
        fun freeBytesOf(context: Context, tree: String): Long? {
            val volumeId = TreeIds.rootIdOf(tree) ?: return null
            return try {
                val manager = context.getSystemService(StorageManager::class.java) ?: return null
                val volume = manager.storageVolumes.firstOrNull { TreeIds.isVolume(volumeId, it.isPrimary, it.uuid) } ?: return null
                val dir = volume.directory ?: return null
                StatFs(dir.path).availableBytes
            } catch (e: Exception) {
                Log.w(TAG, "freeBytesOf: could not read how much room is left (${e.javaClass.simpleName})")
                null
            }
        }
    }
}
