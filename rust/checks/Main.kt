// Drives the generated Kotlin bindings through JNA, as main.swift does. Argument: the fixture folder. Run by checks/toolchain.sh.
import java.io.File
import java.security.MessageDigest
import com.markfoundry.sealedbucket.ffi.*

fun main(args: Array<String>) {
    val dir = args[0]
    fun file(rel: String) = File("$dir/$rel").readBytes()
    val expected = File("$dir/expected.json").readText()
    fun field(json: String, name: String) = Regex("\"$name\"\\s*:\\s*\"([^\"]+)\"").find(json)!!.groupValues[1]
    val thumb = Regex("\"thumbnail\"\\s*:\\s*\\{[^}]*\\}").find(expected)!!.value
    val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    val bits = field(expected, "code").filter { it != '-' }.flatMap { c -> val v = alphabet.indexOf(c); (4 downTo 0).map { (v shr it) and 1 } }
    val secret = ByteArray(16) { b -> (0 until 8).fold(0) { a, i -> a shl 1 or bits[b * 8 + i] }.toByte() }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    val k = openObject(secret, 4u, ByteArray(32), file("bucket/k"))
    check(k.size == 33 && k[0] == 1.toByte())
    val m = k.copyOfRange(1, 33)
    val id = unhex(field(thumb, "id"))
    val plain = openObject(m, 2u, id, file("bucket/t/${field(thumb, "id")}"))
    check(hex(MessageDigest.getInstance("SHA-256").digest(plain)) == field(thumb, "sha256")) { "thumbnail hash" }
    val again = sealObject(m, 2u, id, plain, null)
    check(openObject(m, 2u, id, again).contentEquals(plain))
    val bad = again.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
    try {
        openObject(m, 2u, id, bad)
        error("a changed byte opened")
    } catch (_: FfiException.Tag) {
    }
    check(deriveKey(m, 2u, id, again.copyOfRange(0, 24)).size == 32)
    val signed = signRequest("id", "value", "us-west-004", HttpRequest("GET", "/b/k", listOf(), listOf(Field("host", "h.example")), "UNSIGNED-PAYLOAD"), 1_798_540_200_000L)
    check(signed.map { it.name } == listOf("x-amz-date", "x-amz-content-sha256", "Authorization") && signed[0].value == "20261229T103000Z")
    println("kotlin: k, thumbnail, seal and reopen, tamper refused, derive_key, sign_request: ok")

    // The objects as the app drives them: a Long size and time, bytes for the source key, 1 MiB pushes, one chunk alone.
    val idCheck = Regex("\"idCheck\"\\s*:\\s*\\{[^}]*\\}").find(expected)!!.value
    fun long(json: String, name: String) = Regex("\"$name\"\\s*:\\s*(-?\\d+)").find(json)!!.groupValues[1].toLong()
    Keys(m).use { keys ->
        val source = field(idCheck, "source").toByteArray(Charsets.UTF_8)
        check(hex(keys.id(source, long(idCheck, "size"), long(idCheck, "modifiedMs"))) == field(idCheck, "id")) { "id" }
        val oid = ByteArray(32) { it.toByte() }
        val mib = 1 shl 20
        val content = ByteArray(3 * mib + 7) { (it * 31).toByte() }
        val meta = "{\"id\":\"${hex(oid)}\",\"n\":\"a.mp4\",\"s\":${content.size}}".toByteArray()
        val out = java.io.ByteArrayOutputStream()
        keys.sealer(1u, oid, meta, content.size.toLong()).use { s ->
            for (at in content.indices step mib) out.write(s.push(content.copyOfRange(at, minOf(at + mib, content.size))))
            out.write(s.finish())
        }
        val sealed = out.toByteArray()
        check(openObject(m, 1u, oid, sealed).contentEquals(content)) { "streamed seal" }
        val second = sealed.copyOfRange(24 + 2064 + mib + 16, 24 + 2064 + 2 * (mib + 16))
        check(keys.openChunk(1u, oid, sealed.copyOf(24), content.size.toLong(), 1L, second).contentEquals(content.copyOfRange(mib, 2 * mib))) { "chunk 1" }
        keys.wipe()
        try {
            keys.id(source, 1L, 1L)
            error("wiped keys answered")
        } catch (_: FfiException.Refused) {
        }
    }
    check(codeParse(field(expected, "code")) is CodeRead.Ok && codeParse(field(expected, "vaultCode")) == CodeRead.VaultCode) { "code verdicts" }
    println("kotlin: Keys (id, sealer, openChunk, wipe), Sealer in 1 MiB pushes, codeParse: ok")
}
