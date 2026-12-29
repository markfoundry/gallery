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
}
