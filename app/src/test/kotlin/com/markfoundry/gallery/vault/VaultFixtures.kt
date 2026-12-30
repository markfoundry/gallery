package com.markfoundry.gallery.vault

import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

fun TestEnv.vault() = Vault(File(dir, "vault"), platform)

/** A vault that is set up with [pin] and open. Returns it with its recovery code. */
fun TestEnv.created(pin: String = "135790"): Pair<Vault, RecoveryCode> {
    val v = vault()
    val draft = (v.beginSetup(pin, pin) as SetupStart.Ready).draft
    check(v.finishSetup(draft, draft.recoveryCode.lastFour))
    return v to draft.recoveryCode
}

/** A fake photo library: originals by id, a trash, and switches for every failure the import must survive. */
class FakeLibrary : ImportSource, OriginalsTrasher {
    val files = LinkedHashMap<Long, ByteArray>()
    val modified = HashMap<Long, Long>()
    val trashed = LinkedHashSet<Long>()
    val trashCalls = ArrayList<List<Long>>()
    var refuseTrash = false
    var openFails: (Long) -> Boolean = { false }
    var breakAfterBytes: Map<Long, Int> = emptyMap()
    /** What a broken read throws: an IOException (a read error) or [Killed] (the process dies mid-copy). */
    var breakWith: () -> Throwable = { IOException("read error") }
    var opens = HashMap<Long, Int>()
    /** Called on each open with how many times the item was opened before; may replace its bytes. */
    var onOpen: (Long, Int) -> Unit = { _, _ -> }
    var thumbFails = false
    /** Like a phone without ACCESS_MEDIA_LOCATION: what we read is not the exact original. */
    var redacted = false

    fun add(id: Long, bytes: ByteArray, modifiedSec: Long = 1_700_000_000L): ImportCandidate {
        files[id] = bytes
        modified[id] = modifiedSec
        return ImportCandidate(id, "IMG_$id.jpg", "image/jpeg", false, bytes.size.toLong(), takenMs = id * 1000, album = "Camera", modifiedSec = modifiedSec)
    }

    fun inLibrary(id: Long) = id in files && id !in trashed

    override fun open(item: ImportCandidate): InputStream {
        val sourceId = item.sourceId
        val n = opens.getOrDefault(sourceId, 0)
        opens[sourceId] = n + 1
        onOpen(sourceId, n)
        if (openFails(sourceId)) throw IOException("cannot read")
        val bytes = files[sourceId] ?: throw IOException("gone")
        val limit = breakAfterBytes[sourceId] ?: return ByteArrayInputStream(bytes)
        return object : InputStream() {
            var pos = 0
            override fun read(): Int {
                if (pos >= limit) throw breakWith()
                return if (pos < bytes.size) bytes[pos++].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= limit) throw breakWith()
                if (pos >= bytes.size) return -1
                val n = minOf(len, limit - pos, bytes.size - pos)
                System.arraycopy(bytes, pos, b, off, n)
                pos += n
                return n
            }
        }
    }

    override fun fingerprint(item: ImportCandidate): SourceFingerprint? =
        files[item.sourceId]?.let { SourceFingerprint(it.size.toLong(), modified.getValue(item.sourceId)) }

    override fun thumbnail(item: ImportCandidate): ByteArray? {
        if (thumbFails) throw IOException("no thumbnail")
        return "thumb-${item.sourceId}".toByteArray()
    }

    override fun readsExactBytes(item: ImportCandidate) = !redacted

    override suspend fun trash(items: List<ImportCandidate>): Set<Long> {
        val sourceIds = items.map { it.sourceId }
        trashCalls += sourceIds
        if (refuseTrash) return emptySet()
        trashed += sourceIds
        return sourceIds.toSet()
    }
}

/** Thrown to simulate the process dying: an Error is not caught by the job's `catch (Exception)`. */
class Killed : Error("process killed")

