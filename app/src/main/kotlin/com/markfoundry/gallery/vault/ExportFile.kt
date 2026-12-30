package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import org.json.JSONObject

/** What opens an export file. The PIN does not: the file leaves the phone, where nothing limits guesses. */
sealed interface ExportSecret {
    class Recovery(val code: RecoveryCode) : ExportSecret

    class Passphrase(val chars: CharArray) : ExportSecret
}

/** Readable without any secret: shown before asking for the code. */
data class ExportInfo(val items: Int, val bytes: Long, val createdMs: Long, val hasPassphrase: Boolean)

data class ExportSummary(val items: Int, val bytes: Long)

sealed interface ExportCheck {
    data class Ok(val items: Int, val bytes: Long) : ExportCheck

    data class Damaged(val reason: String) : ExportCheck
}

sealed interface FileImportResult {
    data class Imported(val added: Int, val duplicates: Int) : FileImportResult

    /** "This file is damaged or is not a Vault export". Nothing was added. */
    data class Damaged(val reason: String) : FileImportResult

    data object WrongSecret : FileImportResult

    /** Stopped by the user; the [added] items are complete and verified and stay. */
    data class Stopped(val added: Int) : FileImportResult
}

/**
 * The export file (`.pvault`): everything in the vault in one file that survives uninstalling the app.
 *
 * ```
 * "PVAULTX1" | u32 header length | header JSON | body
 * ```
 * The header (readable) holds the counts, the exporting vault's recovery-code wrapper, and a fresh export
 * key sealed twice: under the vault's metadata key (opened through the recovery code) and, optionally,
 * under Argon2id(passphrase). The body is ONE streaming AEAD ciphertext under the export key, with the
 * magic and header bytes as associated data, so any changed, dropped, reordered or cut-off byte fails.
 * Body records: `'I'` item (meta JSON, media bytes, thumbnail) ... then `'E'` (count, total bytes).
 */
internal object ExportFile {
    private const val MAGIC = "PVAULTX1"
    private const val FORMAT = 1
    private const val MAX_HEADER = 1 shl 20

    private class Header(
        val raw: ByteArray,
        val exportId: String,
        val vaultId: String,
        val createdMs: Long,
        val items: Int,
        val bytes: Long,
        val recovery: KeyHierarchy.RecoveryWrap,
        val byVault: ByteArray,
        val passParams: Argon2Params?,
        val passSalt: ByteArray?,
        val passBlob: ByteArray?,
    ) {
        val ad: ByteArray get() = MAGIC.toByteArray() + raw
    }

    private class Damaged(reason: String) : IOException(reason)

    fun write(
        store: VaultStore,
        items: List<VaultItem>,
        recovery: KeyHierarchy.RecoveryWrap,
        out: OutputStream,
        phrase: CharArray?,
        kdf: PasswordKdf,
        params: Argon2Params,
        createdMs: Long,
        onBytes: (Int) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): ExportSummary {
        val total = items.sumOf { it.sizeBytes }
        val exportId = VaultStore.newUuid()
        val key = ExportKey.generate()
        val keyBytes = key.toBytes()
        val header = JSONObject()
            .put("format", FORMAT).put("exportId", exportId).put("vaultId", store.vaultId).put("created", createdMs)
            .put("items", items.size).put("bytes", total)
            .put("recovery", recovery.toJson())
            .put("byVault", B64.encode(store.metaAead.encrypt(keyBytes, Labels.exportKey(exportId))))
        if (phrase != null) {
            val salt = Rng.bytes(16)
            val kek = derive(kdf, phrase, salt, params)
            header.put(
                "passphrase",
                JSONObject().put("kdf", "argon2id-v19").put("m", params.memoryKiB).put("t", params.iterations).put("p", params.parallelism)
                    .put("salt", B64.encode(salt)).put("blob", B64.encode(Gcm.seal(kek, keyBytes, Labels.exportPassphrase(exportId)))),
            )
            kek.fill(0)
        }
        keyBytes.fill(0)
        val raw = header.toString().toByteArray()

        val head = DataOutputStream(KeepOpen(out))
        head.write(MAGIC.toByteArray())
        head.writeInt(raw.size)
        head.write(raw)
        head.flush()
        val body = DataOutputStream(BufferedOutputStream(key.streaming.newEncryptingStream(KeepOpen(out), MAGIC.toByteArray() + raw), COPY_BUFFER))
        body.use {
            val buf = ByteArray(COPY_BUFFER)
            for (item in items) {
                if (shouldStop()) throw StoppedException()
                val meta = item.toJson().toString().toByteArray()
                body.writeByte('I'.code)
                body.writeInt(meta.size)
                body.write(meta)
                body.writeLong(item.sizeBytes)
                val md = sha256()
                var left = item.sizeBytes
                store.openMedia(item.uuid).use { input ->
                    while (left > 0) {
                        if (shouldStop()) throw StoppedException()
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw Damaged("${item.name} is shorter than recorded")
                        md.update(buf, 0, n)
                        body.write(buf, 0, n)
                        left -= n
                        onBytes(n)
                    }
                    if (input.read() != -1) throw Damaged("${item.name} is longer than recorded")
                }
                if (md.digest().toHex() != item.sha256) throw Damaged("${item.name} does not match its hash")
                val thumb = if (item.hasThumb) store.readThumb(item.uuid) else null
                body.writeInt(thumb?.size ?: 0)
                thumb?.let(body::write)
            }
            body.writeByte('E'.code)
            body.writeInt(items.size)
            body.writeLong(total)
        }
        out.flush()
        return ExportSummary(items.size, total)
    }

    /** Throws [IOException] when this is not an export file. */
    fun readInfo(input: InputStream): ExportInfo {
        val h = readHeader(DataInputStream(input))
        return ExportInfo(h.items, h.bytes, h.createdMs, h.passBlob != null)
    }

    /** Re-reads a file this vault just wrote: every byte decrypts and every item matches [expected]. */
    fun verify(store: VaultStore, input: InputStream, expected: List<VaultItem>): ExportCheck = try {
        val din = DataInputStream(BufferedInputStream(input, COPY_BUFFER))
        val h = readHeader(din)
        if (h.vaultId != store.vaultId) throw Damaged("made by another vault")
        val key = ExportKey.fromBytes(store.metaAead.decrypt(h.byVault, Labels.exportKey(h.exportId)))
        val seen = HashMap<String, String>()
        var bytes = 0L
        readBody(key, h, din) { item, media, _ ->
            val md = sha256()
            val buf = ByteArray(COPY_BUFFER)
            var n = 0L
            while (true) {
                val r = media.read(buf)
                if (r < 0) break
                md.update(buf, 0, r)
                n += r
            }
            if (n != item.sizeBytes || md.digest().toHex() != item.sha256) throw Damaged("${item.name} does not match")
            seen[item.uuid] = item.sha256
            bytes += n
        }
        val want = expected.associate { it.uuid to it.sha256 }
        if (seen != want) throw Damaged("items differ from the vault") else ExportCheck.Ok(seen.size, bytes)
    } catch (e: IOException) {
        ExportCheck.Damaged(e.message ?: "unreadable")
    } catch (e: GeneralSecurityException) {
        ExportCheck.Damaged(e.message ?: "does not decrypt")
    }

    /**
     * Adds the file's items to [store], skipping any whose hash is already there. Each item is re-encrypted
     * under this vault's keys and verified before it counts. A damaged file adds nothing (all rolled back).
     */
    fun importInto(
        store: VaultStore,
        input: InputStream,
        secret: ExportSecret,
        kdf: PasswordKdf,
        now: () -> Long,
        onBytes: (Int) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): FileImportResult {
        val din = DataInputStream(BufferedInputStream(input, COPY_BUFFER))
        val h = try {
            readHeader(din)
        } catch (e: IOException) {
            return FileImportResult.Damaged(e.message ?: "not an export")
        }
        val key = try {
            ExportKey.fromBytes(unwrapKey(h, secret, kdf))
        } catch (_: WrongSecretException) {
            return FileImportResult.WrongSecret
        } catch (e: GeneralSecurityException) {
            return FileImportResult.Damaged(e.message ?: "key does not open")
        }
        val known = store.items.value.mapTo(HashSet()) { it.sha256 }
        val added = ArrayList<String>()
        var duplicates = 0
        return try {
            readBody(key, h, din) { item, media, thumb ->
                if (shouldStop()) throw StoppedException()
                if (item.sha256 in known) {
                    media.drain()
                    duplicates++
                    return@readBody
                }
                val uuid = VaultStore.newUuid()
                added += uuid
                val (sha, size) = store.writeMedia(uuid, media, onBytes, shouldStop)
                if (sha != item.sha256 || size != item.sizeBytes) throw Damaged("${item.name} does not match")
                val t = thumb()
                if (t != null) store.writeThumb(uuid, t)
                if (store.hashMedia(uuid) != sha) throw Damaged("${item.name} did not verify")
                store.commit(item.copy(uuid = uuid, importedMs = now(), hasThumb = t != null), flush = false)
                known += sha
            }
            store.flushIndex()
            FileImportResult.Imported(added.size, duplicates)
        } catch (_: StoppedException) {
            added.filterNot(store::hasMeta).forEach(store::discard)
            store.flushIndex()
            FileImportResult.Stopped(added.count(store::hasMeta))
        } catch (e: Exception) {
            store.remove(added)
            FileImportResult.Damaged(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun unwrapKey(h: Header, secret: ExportSecret, kdf: PasswordKdf): ByteArray = when (secret) {
        is ExportSecret.Recovery -> {
            val keys = KeyHierarchy.unwrapRecovery(h.vaultId, h.recovery, secret.code)
            keys.meta.decrypt(h.byVault, Labels.exportKey(h.exportId))
        }
        is ExportSecret.Passphrase -> {
            val blob = h.passBlob ?: throw WrongSecretException()
            val kek = try {
                derive(kdf, secret.chars, h.passSalt!!, h.passParams!!)
            } catch (_: OutOfMemoryError) { // within the bounds, but this phone's heap is smaller than the maker's
                throw GeneralSecurityException("not enough memory to open the passphrase")
            }
            try {
                Gcm.open(kek, blob, Labels.exportPassphrase(h.exportId))
            } catch (_: GeneralSecurityException) {
                throw WrongSecretException()
            } finally {
                kek.fill(0)
            }
        }
    }

    private fun readHeader(din: DataInputStream): Header {
        val magic = ByteArray(MAGIC.length)
        try {
            din.readFully(magic)
        } catch (_: EOFException) {
            throw IOException("not an export")
        }
        if (String(magic) != MAGIC) throw IOException("not an export")
        val len = din.readInt()
        if (len !in 2..MAX_HEADER) throw IOException("not an export")
        val raw = ByteArray(len).also(din::readFully)
        return try {
            val o = JSONObject(String(raw))
            if (o.getInt("format") != FORMAT) throw IOException("newer export format")
            val p = o.optJSONObject("passphrase")
            Header(
                raw = raw, exportId = o.getString("exportId"), vaultId = o.getString("vaultId"), createdMs = o.getLong("created"),
                items = o.getInt("items"), bytes = o.getLong("bytes"),
                recovery = KeyHierarchy.RecoveryWrap.fromJson(o.getJSONObject("recovery")),
                byVault = B64.decode(o.getString("byVault")),
                // From the file, so possibly crafted: a cost beyond what this app ever asks for is refused here, before
                // anything is derived (an unbounded one could exhaust memory or run for hours).
                passParams = p?.let { Argon2Params.bounded(it.getInt("m"), it.getInt("t"), it.getInt("p")) ?: throw IOException("passphrase cost out of range") },
                passSalt = p?.let { B64.decode(it.getString("salt")) },
                passBlob = p?.let { B64.decode(it.getString("blob")) },
            )
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("not an export", e)
        }
    }

    /** Calls [onItem] with each item, a stream of exactly its media bytes (to be read to the end), and its thumbnail. */
    private fun readBody(key: ExportKey, h: Header, din: DataInputStream, onItem: (VaultItem, InputStream, () -> ByteArray?) -> Unit) {
        val body = DataInputStream(BufferedInputStream(key.streaming.newDecryptingStream(din, h.ad), COPY_BUFFER))
        var count = 0
        var total = 0L
        while (true) {
            when (body.readByte().toInt().toChar()) {
                'I' -> {
                    val meta = ByteArray(body.readInt().also { if (it !in 2..MAX_HEADER) throw Damaged("bad record") }).also(body::readFully)
                    val item = VaultItem.fromJson(JSONObject(String(meta)))
                    val len = body.readLong()
                    if (len != item.sizeBytes) throw Damaged("bad record")
                    val media = Bounded(body, len)
                    var thumb: ByteArray? = null
                    var thumbRead = false
                    val readThumb = {
                        if (!thumbRead) {
                            media.drain()
                            val n = body.readInt()
                            if (n !in 0..MAX_HEADER * 8) throw Damaged("bad record")
                            thumb = if (n == 0) null else ByteArray(n).also(body::readFully)
                            thumbRead = true
                        }
                        thumb
                    }
                    onItem(item, media, readThumb)
                    readThumb()
                    count++
                    total += len
                }
                'E' -> {
                    if (body.readInt() != count || body.readLong() != total) throw Damaged("counts differ")
                    if (count != h.items || total != h.bytes) throw Damaged("counts differ from header")
                    if (body.read() != -1) throw Damaged("data after the end")
                    return
                }
                else -> throw Damaged("bad record")
            }
        }
    }

    private fun derive(kdf: PasswordKdf, chars: CharArray, salt: ByteArray, params: Argon2Params): ByteArray {
        val bytes = String(chars).toByteArray()
        try {
            return kdf.derive(bytes, salt, params)
        } finally {
            bytes.fill(0)
        }
    }

    /** Exactly [left] bytes of [inner]; fewer means the file was cut. */
    private class Bounded(private val inner: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = inner.read()
            if (b < 0) throw EOFException("cut short") else left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = inner.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException("cut short")
            left -= n
            return n
        }

        override fun close() = Unit
    }

    private fun InputStream.drain() {
        val buf = ByteArray(COPY_BUFFER)
        while (read(buf) >= 0) Unit
    }

    private class KeepOpen(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }
}
