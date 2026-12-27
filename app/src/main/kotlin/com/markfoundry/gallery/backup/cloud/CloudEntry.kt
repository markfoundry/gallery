package com.markfoundry.gallery.backup.cloud

import com.markfoundry.gallery.vault.RecoveryCode
import com.markfoundry.gallery.vault.hkdfSha256
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONException
import org.json.JSONObject

/**
 * What the bucket knows about one backed-up file, readable only with the keys (docs/CLOUD_BACKUP.md section 5): written in the
 * object's own metadata block and in an index segment. [sha256] is null in the block (the hash is only known after the last
 * byte) and for a file found by `HEAD` after a lost ledger.
 */
data class CloudEntry(
    val id: String,
    val name: String,
    val folder: String,
    val mime: String,
    val size: Long,
    val modifiedMs: Long,
    val takenMs: Long,
    val width: Int,
    val height: Int,
    val privateFolder: Boolean,
    val sha256: String?,
    val thumbnail: Boolean,
    val atMs: Long,
) {
    fun toJson(withHash: Boolean = true): String = JSONObject()
        .put("v", CloudFormat.VERSION)
        .put("id", id)
        .put("n", name)
        .put("d", folder)
        .put("m", mime)
        .put("s", size)
        .put("mod", modifiedMs)
        .put("t", takenMs)
        .put("w", width)
        .put("h", height)
        .put("p", privateFolder)
        .also { if (withHash && sha256 != null) it.put("h256", sha256) }
        .put("th", thumbnail)
        .put("at", atMs)
        .toString()

    /** The JSON for the 2048-byte metadata block: the hash is left out, and a long folder, then a long name, is cut to fit. */
    fun blockJson(): ByteArray {
        var e = copy(sha256 = null)
        var json = e.toJson().toByteArray(Charsets.UTF_8)
        if (json.size > MAX_BLOCK_JSON) {
            e = e.copy(folder = "")
            json = e.toJson().toByteArray(Charsets.UTF_8)
        }
        while (json.size > MAX_BLOCK_JSON && e.name.isNotEmpty()) {
            e = e.copy(name = e.name.dropLast(e.name.length.coerceAtMost(8)))
            json = e.toJson().toByteArray(Charsets.UTF_8)
        }
        return json
    }

    companion object {
        const val MAX_BLOCK_JSON = CloudFormat.META_PLAIN - 2

        fun fromJson(line: String): CloudEntry? = try {
            val o = JSONObject(line)
            CloudEntry(
                id = o.getString("id"),
                name = o.getString("n"),
                folder = o.optString("d"),
                mime = o.optString("m"),
                size = o.getLong("s"),
                modifiedMs = o.optLong("mod"),
                takenMs = o.optLong("t"),
                width = o.optInt("w"),
                height = o.optInt("h"),
                privateFolder = o.optBoolean("p"),
                sha256 = o.optString("h256").takeIf { it.isNotEmpty() },
                thumbnail = o.optBoolean("th"),
                atMs = o.optLong("at"),
            )
        } catch (e: JSONException) {
            null
        }

        /** Entries as a segment's plaintext: one JSON line each. */
        fun lines(entries: List<CloudEntry>): ByteArray = entries.joinToString("\n") { it.toJson() }.toByteArray(Charsets.UTF_8)

        fun parseLines(plain: ByteArray): List<CloudEntry> = String(plain, Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.mapNotNull(::fromJson).toList()

        /** The entries of several segments as a reader sees them: one per id, the latest write winning. */
        fun merge(all: List<CloudEntry>): List<CloudEntry> = all.groupBy { it.id }.values.map { same -> same.maxByOrNull { it.atMs }!! }
    }
}

/** The repository's own objects: `repo.json`, the key object `k` and the code-derived check (docs/CLOUD_BACKUP.md sections 2 and 6). */
object CloudRepo {
    private val b64 = Base64.getUrlEncoder().withoutPadding()

    fun newMaster(): ByteArray = com.markfoundry.gallery.vault.Rng.bytes(32)

    /** `HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check")`, base64url: proves a typed code is the right one. */
    fun check(code: RecoveryCode): String {
        val key = hkdfSha256(code.secret, "gcb1".toByteArray(), "gcb1/check".toByteArray(), 32)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return b64.encodeToString(mac.doFinal("gcb1 key check".toByteArray()))
        } finally {
            key.fill(0)
        }
    }

    fun repoJson(code: RecoveryCode): ByteArray = JSONObject().put("gcb", CloudFormat.VERSION).put("check", check(code)).toString().toByteArray()

    /** What `repo.json` says: the check and the version, or null when it is not one of ours. */
    data class Repo(val version: Int, val check: String)

    fun parseRepo(bytes: ByteArray): Repo? = try {
        val o = JSONObject(String(bytes, Charsets.UTF_8))
        if (o.length() != 2) null else Repo(o.getInt("gcb"), o.getString("check"))
    } catch (e: JSONException) {
        null
    }

    /** The key object: [master] wrapped by a key made from [code]. */
    fun wrapMaster(code: RecoveryCode, master: ByteArray): ByteArray =
        CloudSeal.seal(code.secret, CloudFormat.KIND_KEY, CloudFormat.NO_ID, byteArrayOf(CloudFormat.VERSION.toByte()) + master)

    /** The master key, or [CloudCryptoException] for a wrong code or a changed object. */
    fun unwrapMaster(code: RecoveryCode, keyObject: ByteArray): ByteArray {
        val plain = CloudSeal.open(code.secret, CloudFormat.KIND_KEY, CloudFormat.NO_ID, keyObject)
        if (plain.size != 33 || plain[0].toInt() != CloudFormat.VERSION) throw CloudCryptoException("the key object is not one of ours")
        return plain.copyOfRange(1, 33)
    }
}
