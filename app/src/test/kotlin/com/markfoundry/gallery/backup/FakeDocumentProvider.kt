package com.markfoundry.gallery.backup

import android.provider.DocumentsContract.Document
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * A document provider in memory, behaving like the external storage one: a tree of folders and files by document id, a
 * created document whose name is taken gets "name (1)", and every failure a real drive has can be switched on. Tests of
 * [SafBackupTarget] run against it, since DocumentsContract itself is not there in unit tests.
 */
internal class FakeDocumentProvider : DocumentOps {
    class Node(val id: String, var parent: String?, var name: String, val dir: Boolean, var mime: String) {
        var bytes = ByteArray(0)
        var canRename = true
        var modified = 1_000L
    }

    val nodes = LinkedHashMap<String, Node>()
    private var next = 1
    val root = Node("root", null, "tree", true, Document.MIME_TYPE_DIR).also { nodes["root"] = it }

    var online = true
    var renameSupported = true
    /** A provider that says it can rename but does not (returns null). */
    var renameReturnsNull = false
    var renameThrows: RuntimeException? = null
    var createThrows: RuntimeException? = null
    var writeError: String? = null
    var syncError: String? = null
    /** Names whose written bytes come out flipped (a drive that corrupts). */
    var corruptNames = emptySet<String>()
    var refuseCreateOf = emptySet<String>()
    /** A write-protected card: creating anything fails the way the external storage provider reports it. */
    var readOnly = false
    /** The card is write-protected but its folders still say they take new files (a provider that does not check). */
    var flagsLie = false
    var autoRename = true
    /** Names the provider gives a new document instead of the one asked for (a provider that rewrites names). */
    var namesOnCreate = emptyMap<String, String>()
    /** A create of a taken name hands back the document that is there, not a new one (a provider that does not check). */
    var returnsExistingOnCreate = false
    /** Opening any document that is not a partial file of ours for writing throws this. */
    var openWriteThrows: RuntimeException? = null
    var openReadOfPhotosThrows: RuntimeException? = null
    var sizeUnknown = false
    var childrenCalls = 0
    val deleted = mutableListOf<String>()
    val created = mutableListOf<String>()

    fun node(path: String): Node? {
        var cur: Node = root
        for (part in path.split('/').filter { it.isNotEmpty() }) {
            cur = nodes.values.firstOrNull { it.parent == cur.id && it.name == part } ?: return null
        }
        return cur
    }

    fun put(path: String, bytes: ByteArray = ByteArray(0)): Node {
        var cur: Node = root
        val parts = path.split('/').filter { it.isNotEmpty() }
        for ((i, part) in parts.withIndex()) {
            val last = i == parts.lastIndex
            cur = nodes.values.firstOrNull { it.parent == cur.id && it.name == part }
                ?: Node("n${next++}", cur.id, part, dir = !last || path.endsWith("/"), mime = if (!last || path.endsWith("/")) Document.MIME_TYPE_DIR else "application/octet-stream").also { nodes[it.id] = it }
        }
        cur.bytes = bytes
        return cur
    }

    /** Every file under the tree: path to size, sorted. */
    fun files(): List<String> = nodes.values.filter { !it.dir }.map { pathOf(it) }.sorted()

    fun pathOf(n: Node): String {
        val parts = ArrayList<String>()
        var cur: Node? = n
        while (cur != null && cur.parent != null) {
            parts += cur.name
            cur = nodes[cur.parent]
        }
        return parts.reversed().joinToString("/")
    }

    private fun taken(parent: String, name: String) = nodes.values.any { it.parent == parent && it.name.equals(name, ignoreCase = true) }

    private fun unique(parent: String, name: String): String {
        if (!autoRename || !taken(parent, name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (taken(parent, "$base ($n)$ext")) n++
        return "$base ($n)$ext"
    }

    private fun child(n: Node) = DocChild(
        n.id, n.name, n.mime, if (sizeUnknown || n.dir) -1L else n.bytes.size.toLong(), n.modified,
        (if (n.canRename && renameSupported) Document.FLAG_SUPPORTS_RENAME else 0) or
            (if (n.dir && (!readOnly || flagsLie)) Document.FLAG_DIR_SUPPORTS_CREATE else 0),
    )

    override fun children(parentId: String): List<DocChild> {
        childrenCalls++
        if (!online) throw TargetUnavailable("the drive is not there")
        return nodes.values.filter { it.parent == parentId }.map(::child)
    }

    override fun create(parentId: String, mime: String, name: String): String? {
        if (!online) throw IllegalStateException("provider gone")
        createThrows?.let { throw it }
        if (readOnly) {
            // FileSystemProvider.createDocument: a failed mkdir says only that, a failed touch carries the errno text.
            throw if (mime == Document.MIME_TYPE_DIR) IllegalStateException("Failed to mkdir /storage/1234-ABCD/$name")
            else IllegalStateException("Failed to touch /storage/1234-ABCD/$name: java.io.IOException: Read-only file system")
        }
        if (name in refuseCreateOf) return null
        if (returnsExistingOnCreate) nodes.values.firstOrNull { it.parent == parentId && it.name == name }?.let { return it.id }
        val n = Node("n${next++}", parentId, namesOnCreate[name] ?: unique(parentId, name), mime == Document.MIME_TYPE_DIR, mime)
        nodes[n.id] = n
        created += name
        return n.id
    }

    override fun rename(docId: String, name: String): String? {
        renameThrows?.let { throw it }
        if (renameReturnsNull) return null
        val n = nodes[docId] ?: return null
        n.name = unique(n.parent!!, name)
        return n.id
    }

    override fun delete(docId: String): Boolean {
        val n = nodes.remove(docId) ?: return false
        deleted += n.name
        nodes.values.removeAll { it.parent == docId }
        return true
    }

    override fun openWrite(docId: String): DocWriter? {
        val n = nodes[docId] ?: return null
        if (!n.name.endsWith(".photos-part")) openWriteThrows?.let { throw it }
        val buffer = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                writeError?.let { throw IOException(it) }
                super.write(b, off, len)
            }

            override fun write(b: Int) {
                writeError?.let { throw IOException(it) }
                super.write(b)
            }

            override fun close() {
                val data = toByteArray()
                if (n.name in corruptNames && data.isNotEmpty()) data[data.size / 2] = (data[data.size / 2].toInt() xor 0x55).toByte()
                n.bytes = data
            }
        }
        return DocWriter(buffer as OutputStream) { syncError?.let { throw IOException(it) } }
    }

    override fun openRead(docId: String): InputStream? {
        val n = nodes[docId] ?: return null
        if (!n.name.endsWith(".photos-part") && n.bytes.isNotEmpty()) openReadOfPhotosThrows?.let { throw it }
        return ByteArrayInputStream(n.bytes)
    }

    override fun info(docId: String): DocChild? = nodes[docId]?.let(::child)

    override fun reachable(): Boolean = online
}
