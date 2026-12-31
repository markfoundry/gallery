package com.markfoundry.gallery.vault

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.security.GeneralSecurityException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One photo or video in the vault, as its encrypted metadata records it. */
data class VaultItem(
    val uuid: String,
    val name: String,
    val mime: String,
    val isVideo: Boolean,
    /** Plaintext size and SHA-256 of the original bytes. */
    val sizeBytes: Long,
    val sha256: String,
    val takenMs: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    /** The folder (bucket) and relative path it came from, for "Move out" and display. */
    val album: String,
    val relativePath: String,
    val favorite: Boolean,
    val importedMs: Long,
    val hasThumb: Boolean,
    /** The library item it came from and that item's modified time when copied (to check before trashing). */
    val sourceId: Long = 0,
    val sourceModifiedSec: Long = 0,
    /**
     * The date Move out writes into the new file: set in Photos or recorded by the camera, 0 for an estimate. Items
     * moved in before this was kept have 0, so Move out writes no date for them ([takenMs] may be an estimate).
     */
    val fileDateMs: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("uuid", uuid).put("name", name).put("mime", mime).put("video", isVideo)
        .put("size", sizeBytes).put("sha256", sha256).put("taken", takenMs)
        .put("w", width).put("h", height).put("duration", durationMs)
        .put("album", album).put("path", relativePath).put("favorite", favorite)
        .put("imported", importedMs).put("thumb", hasThumb)
        .put("sourceId", sourceId).put("sourceModified", sourceModifiedSec).put("fileDate", fileDateMs)

    companion object {
        fun fromJson(o: JSONObject) = VaultItem(
            uuid = o.getString("uuid"), name = o.getString("name"), mime = o.getString("mime"), isVideo = o.getBoolean("video"),
            sizeBytes = o.getLong("size"), sha256 = o.getString("sha256"), takenMs = o.getLong("taken"),
            width = o.optInt("w"), height = o.optInt("h"), durationMs = o.optLong("duration"),
            album = o.optString("album"), relativePath = o.optString("path"), favorite = o.optBoolean("favorite"),
            importedMs = o.getLong("imported"), hasThumb = o.optBoolean("thumb"),
            sourceId = o.optLong("sourceId"), sourceModifiedSec = o.optLong("sourceModified"), fileDateMs = o.optLong("fileDate"),
        )
    }
}

class VaultLockedException : IllegalStateException("vault is locked")

/** Why the viewer could not show an item. Only [DAMAGED] may offer to remove it: the Vault has no Trash. */
enum class ViewFailure { CANNOT_SHOW, DAMAGED }

/** The user stopped a long job; whatever was half done for the current item has been removed. */
class StoppedException : IOException("stopped")

/** What [VaultStore.load] found and fixed. */
data class LoadReport(
    val items: Int,
    val rebuiltIndex: Boolean,
    val removedLeftovers: Int,
    /** Items whose media file is gone (shown as damaged). */
    val missingFiles: Int,
    /** `.meta` files that do not decrypt; their files are kept. */
    val unreadable: Int = 0,
)

/**
 * The open vault's files, under `noBackupFilesDir/vault/`:
 * - `<uuid>.bin`: the photo or video, streaming AEAD with the UUID in the associated data (random access).
 * - `<uuid>.meta`: the item's metadata, AEAD. Its presence is the commit point: an item is in the vault
 *   exactly when its `.meta` exists.
 * - `<uuid>.thumb`: a small JPEG thumbnail, AEAD. Decrypted to memory only.
 * - `index.bin`: every item's metadata in one AEAD blob, so opening the vault reads one file. It is a cache
 *   of the `.meta` files and is rebuilt from them when it is missing, damaged or out of date.
 *
 * Holds the keys until [close]; after that every call throws [VaultLockedException].
 */
class VaultStore internal constructor(
    val dir: File,
    val vaultId: String,
    keys: VaultKeys,
    private val durability: Durability,
) {
    @Volatile
    private var keys: VaultKeys? = keys

    /** Changes with every unlock; image cache keys include it so a locked vault's bitmaps are never reused. */
    val sessionId: String = UUID.randomUUID().toString()

    private val _items = MutableStateFlow<List<VaultItem>>(emptyList())

    /** Newest first by capture time. */
    val items: StateFlow<List<VaultItem>> = _items.asStateFlow()

    val isOpen: Boolean get() = keys != null

    internal fun keys(): VaultKeys = keys ?: throw VaultLockedException()
    internal val metaAead get() = keys().meta
    private val media get() = keys().media

    fun close() {
        keys = null
        _items.value = emptyList()
    }

    fun mediaFile(uuid: String) = File(dir, "$uuid$MEDIA")
    private fun metaFile(uuid: String) = File(dir, "$uuid$META")
    private fun thumbFile(uuid: String) = File(dir, "$uuid$THUMB")
    private fun partFile(uuid: String) = File(dir, "$uuid$PART")
    private val indexFile get() = File(dir, INDEX)

    fun item(uuid: String): VaultItem? = _items.value.firstOrNull { it.uuid == uuid }

    /**
     * Reads the index, reconciles it with the `.meta` files and removes leftovers of interrupted work
     * (files of items that never committed), except those of [protectedUuids] (an import in progress).
     */
    fun load(protectedUuids: Set<String> = emptySet()): LoadReport {
        val onDisk = listUuids(META)
        var rebuilt = false
        val fromIndex = readIndex()
        val byUuid = LinkedHashMap<String, VaultItem>()
        fromIndex?.forEach { if (it.uuid in onDisk) byUuid[it.uuid] = it }
        for (uuid in onDisk) {
            if (uuid !in byUuid) readMeta(uuid)?.let { byUuid[uuid] = it }
        }
        if (fromIndex == null || fromIndex.size != byUuid.size || fromIndex.any { it.uuid !in byUuid }) rebuilt = true
        publish(byUuid.values)
        if (rebuilt) flushIndexIfRoom()

        // Files of an item with a .meta on disk are never removed here, even when that .meta does not decrypt.
        // Half-written atomic replacements (*.tmp) are never read, so they always go.
        var removed = 0
        dir.listFiles()?.forEach { f ->
            val uuid = uuidOf(f.name)
            val leftover = f.name.endsWith(".tmp") ||
                (uuid != null && (f.name.endsWith(PART) || (uuid !in onDisk && uuid !in protectedUuids)))
            if (leftover && f.delete()) removed++
        }
        val missing = byUuid.keys.count { !mediaFile(it).isFile }
        return LoadReport(byUuid.size, rebuilt, removed, missing, unreadable = onDisk.size - byUuid.size)
    }

    /**
     * Encrypts [input] into the item's media file: written to `.part`, fsynced, then renamed into place.
     * Returns the plaintext SHA-256 and size. On any failure (including [StoppedException]) nothing is left.
     */
    internal fun writeMedia(
        uuid: String,
        input: InputStream,
        onBytes: (Int) -> Unit = {},
        shouldStop: () -> Boolean = { false },
        beforeRename: () -> Unit = {},
    ): Pair<String, Long> {
        val aead = media
        val part = partFile(uuid)
        try {
            val md = sha256()
            var size = 0L
            FileOutputStream(part).use { fos ->
                aead.newEncryptingStream(KeepOpen(fos), Labels.media(uuid)).use { enc ->
                    val buf = ByteArray(COPY_BUFFER)
                    while (true) {
                        if (shouldStop()) throw StoppedException()
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        enc.write(buf, 0, n)
                        size += n
                        onBytes(n)
                    }
                }
                durability.syncFile(fos)
            }
            beforeRename()
            durability.renameAtomically(part, mediaFile(uuid))
            return md.digest().toHex() to size
        } catch (e: Throwable) {
            part.delete()
            throw e
        }
    }

    /** The decrypted bytes as a stream. A changed, cut or swapped file fails while reading, not before. */
    fun openMedia(uuid: String): InputStream = media.newDecryptingStream(mediaFile(uuid).inputStream(), Labels.media(uuid))

    /**
     * Random access to the decrypted bytes (video seeking). Only the segments read are decrypted. The first
     * segment is read up front: Tink picks the key on the first read, and `size()` needs it.
     */
    fun openMediaSeekable(uuid: String): SeekableByteChannel {
        val ch = media.newSeekableDecryptingChannel(FileChannel.open(mediaFile(uuid).toPath(), StandardOpenOption.READ), Labels.media(uuid))
        try {
            ch.read(ByteBuffer.allocate(1))
            ch.position(0)
        } catch (e: Throwable) {
            ch.close()
            throw e
        }
        return ch
    }

    /** Decrypts the whole file and returns its SHA-256. Throws when the file is missing or damaged. */
    fun hashMedia(uuid: String, onBytes: (Int) -> Unit = {}): String = openMedia(uuid).use { sha256Hex(it, onBytes) }

    /** True when the file decrypts completely and matches the recorded hash. */
    fun verify(uuid: String): Boolean {
        val item = item(uuid) ?: return false
        return try {
            hashMedia(uuid) == item.sha256
        } catch (_: IOException) {
            false
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    /**
     * What to say after an item failed to display. A failed decode or playback says nothing about the stored
     * file (memory, a format this phone cannot draw, a busy codec), so the file itself is checked: it is
     * [ViewFailure.DAMAGED] only when it is still an item of this open vault and fails [verify]. Reads the
     * whole file, so call it off the main thread.
     */
    fun whyNotShown(uuid: String): ViewFailure {
        fun stillHere() = isOpen && item(uuid) != null
        if (!stillHere()) return ViewFailure.CANNOT_SHOW
        val intact = try {
            verify(uuid)
        } catch (_: RuntimeException) {
            // Locked while reading: no verdict.
            return ViewFailure.CANNOT_SHOW
        }
        return if (intact || !stillHere()) ViewFailure.CANNOT_SHOW else ViewFailure.DAMAGED
    }

    internal fun writeThumb(uuid: String, jpeg: ByteArray) =
        durability.writeAtomically(thumbFile(uuid), metaAead.encrypt(jpeg, Labels.thumb(uuid)))

    /** The thumbnail JPEG in memory, or null when there is none or it does not decrypt. */
    fun readThumb(uuid: String): ByteArray? {
        val f = thumbFile(uuid)
        if (!f.isFile) return null
        return try {
            metaAead.decrypt(f.readBytes(), Labels.thumb(uuid))
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    fun hasMeta(uuid: String) = metaFile(uuid).isFile

    /** Writes the item's metadata: from this moment the item is in the vault. Call only after verifying. */
    internal fun commit(item: VaultItem, flush: Boolean = true) {
        durability.writeAtomically(metaFile(item.uuid), metaAead.encrypt(item.toJson().toString().toByteArray(), Labels.meta(item.uuid)))
        publish(_items.value.filter { it.uuid != item.uuid } + item)
        if (flush) flushIndex()
    }

    /**
     * Deletes items for good: metadata first (the item leaves the vault), then its files. A lock that lands on the way
     * ends it with [VaultLockedException] at the next item: the items not reached stay in the vault, and the files of those
     * already gone, with the stale index, are cleared by the next [load]. [beforeEach] runs before each item (tests lock here).
     */
    fun remove(uuids: Collection<String>, beforeEach: (uuid: String) -> Unit = {}) {
        val gone = uuids.toSet()
        for (uuid in gone) {
            beforeEach(uuid)
            keys() // locked: stop here, before this item's metadata goes
            metaFile(uuid).delete()
        }
        publish(_items.value.filter { it.uuid !in gone })
        flushIndexIfRoom()
        for (uuid in gone) discard(uuid)
    }

    /** Removes every file of an item that was never committed (or was just removed). */
    internal fun discard(uuid: String) {
        for (f in listOf(partFile(uuid), mediaFile(uuid), thumbFile(uuid))) f.delete()
    }

    /**
     * The index is only a cache of the `.meta` files: when it cannot be written (a full disk) the items stay as they are in
     * memory and the next [load] rebuilds it. Opening the Vault, or deleting from it to make room, must not fail for that.
     */
    private fun flushIndexIfRoom() {
        try {
            flushIndex()
        } catch (_: IOException) {
        }
    }

    fun flushIndex() {
        val arr = JSONArray()
        _items.value.forEach { arr.put(it.toJson()) }
        val plain = JSONObject().put("format", 1).put("items", arr).toString().toByteArray()
        durability.writeAtomically(indexFile, metaAead.encrypt(plain, Labels.index(vaultId)))
    }

    private fun readIndex(): List<VaultItem>? {
        val f = indexFile
        if (!f.isFile) return null
        return try {
            val o = JSONObject(String(metaAead.decrypt(f.readBytes(), Labels.index(vaultId))))
            val arr = o.getJSONArray("items")
            List(arr.length()) { VaultItem.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            null
        }
    }

    private fun readMeta(uuid: String): VaultItem? = try {
        val item = VaultItem.fromJson(JSONObject(String(metaAead.decrypt(metaFile(uuid).readBytes(), Labels.meta(uuid)))))
        item.takeIf { it.uuid == uuid }
    } catch (_: Exception) {
        null
    }

    private fun publish(items: Collection<VaultItem>) {
        _items.value = items.sortedWith(compareByDescending<VaultItem> { it.takenMs }.thenByDescending { it.importedMs })
    }

    private fun listUuids(suffix: String): Set<String> =
        dir.listFiles()?.mapNotNullTo(HashSet()) { f -> if (f.name.endsWith(suffix)) uuidOf(f.name) else null } ?: emptySet()

    /** Lets the encrypting stream finish without closing the file, so it can be fsynced first. */
    private class KeepOpen(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    internal companion object {
        const val MEDIA = ".bin"
        const val META = ".meta"
        const val THUMB = ".thumb"
        const val PART = ".part"
        const val INDEX = "index.bin"
        private val UUID_PREFIX = Regex("^([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.")

        fun uuidOf(name: String): String? = UUID_PREFIX.find(name)?.groupValues?.get(1)

        fun newUuid(): String = UUID.randomUUID().toString()
    }
}
