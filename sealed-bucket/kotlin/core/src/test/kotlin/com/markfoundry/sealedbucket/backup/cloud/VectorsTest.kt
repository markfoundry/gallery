package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.net.BucketCredentials
import com.markfoundry.sealedbucket.net.SigV4
import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SigV4 and recovery code vectors (`vectors/sigv4`, `vectors/code`, see `vectors/README.md`), made by this app's own signer and code parser so Kotlin
 * stays the source of truth; every other port reads them. **It fails when the committed files are not what the code makes now** (or are missing). The
 * published and independently computed signatures are also held as literals by [com.markfoundry.sealedbucket.net.SigV4Test] and `SigV4PresignTest`, so a
 * signer bug cannot be written into the file as truth. To make them again: `WRITE_VECTORS=1 ./gradlew :core:test --tests '*VectorsTest*' --rerun`.
 */
class VectorsTest {
    private val root = File("../../vectors")

    @Test
    fun theCommittedVectorsAreWhatTheCodeMakesNow() {
        val made = mapOf("sigv4/sigv4.json" to sigv4(), "code/codes.json" to codes()).mapValues { (VectorJson.write(it.value) + "\n").toByteArray() }
        if (System.getenv("WRITE_VECTORS") == "1") for ((path, bytes) in made) File(root, path).also { it.parentFile.mkdirs() }.writeBytes(bytes)
        val differ = made.filter { (path, bytes) -> File(root, path).let { !it.isFile || !it.readBytes().contentEquals(bytes) } }.keys
        assertEquals("missing or not what the code makes now: run this test with WRITE_VECTORS=1, then the other ports' tests", emptySet<String>(), differ)
    }

    @Test
    fun theReadmeIsShortAndNamesEveryPartOfTheFolder() {
        val readme = File(root, "README.md").readText()
        assertTrue("at most 30 lines", readme.trimEnd().lines().size <= 30)
        val parts = root.listFiles()!!.filter { it.name != "README.md" }.map { if (it.isDirectory) "${it.name}/" else it.name }
        assertEquals(setOf("repo/", "share/", "sigv4/", "code/", "lines2/", "userdata/", "restore-queue/"), parts.toSet())
        for (p in parts) assertTrue("the README names $p", readme.contains("`$p"))
    }

    private fun sha(b: ByteArray) = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    /** Each signer's id and value as parts to join, so no file or source holds a key-shaped text. */
    private val signers = linkedMapOf(
        "aws-example" to (listOf("AKIA", "IOSFODNN7EXAMPLE") to listOf("wJalrXUtnFEMI", "/K7MDENG/", "bPxRfiCY", "EXAMPLEKEY")),
        "fixture" to (listOf("fixture-key-id") to listOf("fixture-", "signing-value")),
    )

    private fun credentials(signer: String) = signers.getValue(signer).let { (id, value) -> BucketCredentials(id.joinToString(""), value.joinToString("")) }

    private class Header(
        val name: String, val from: String, val signer: String, val region: String, val date: String, val method: String, val path: String,
        val query: List<Pair<String, String>>, val headers: List<Pair<String, String>>, val payload: String,
    )

    private class Presign(val name: String, val from: String, val signer: String, val region: String, val date: String, val host: String, val path: String, val expires: Long)

    private fun sigv4(): Map<String, Any?> {
        val aws = "examplebucket.s3.amazonaws.com"
        val b2 = "s3.us-west-004.backblazeb2.com"
        val d13 = "20130524T000000Z"
        val d26 = "20261229T103000Z"
        val doc = "the AWS documentation"
        val python = "Python's hmac, computed apart"
        val app = "this app's signer, agreed by the other ports"
        val id64 = sha("vectors object".toByteArray())
        val empty = SigV4.EMPTY_SHA256
        val header = listOf(
            Header("GET with a Range", doc, "aws-example", "us-east-1", d13, "GET", "/test.txt", emptyList(), listOf("Host" to aws, "Range" to "bytes=0-9"), empty),
            Header(
                "PUT of a name with a dollar", doc, "aws-example", "us-east-1", d13, "PUT", "/test\$file.text", emptyList(),
                listOf("Host" to aws, "Date" to "Fri, 24 May 2013 00:00:00 GMT", "x-amz-storage-class" to "REDUCED_REDUNDANCY"), sha("Welcome to Amazon S3.".toByteArray()),
            ),
            Header("a query name with no value", doc, "aws-example", "us-east-1", d13, "GET", "/", listOf("lifecycle" to ""), listOf("Host" to aws), empty),
            Header("two query parts, sorted by name", doc, "aws-example", "us-east-1", d13, "GET", "/", listOf("prefix" to "J", "max-keys" to "2"), listOf("Host" to aws), empty),
            Header(
                "a path style part in a B2 region", python, "aws-example", "us-west-004", "20261227T101500Z", "PUT", "/my.bucket/o/ab c",
                listOf("uploadId" to "a/b", "partNumber" to "2"), listOf("Host" to b2, "Content-Type" to "application/octet-stream"), sha("abc".toByteArray()),
            ),
            Header("a ranged GET of an original", app, "fixture", "us-west-004", d26, "GET", "/my.bucket/phone/o/$id64", emptyList(), listOf("Host" to b2, "Range" to "bytes=0-2087"), empty),
            Header(
                "a part PUT with metadata", app, "fixture", "us-west-004", d26, "PUT", "/my.bucket/phone/o/$id64", listOf("partNumber" to "3", "uploadId" to "2~abc+/="),
                listOf("Host" to b2, "Content-Type" to "application/octet-stream", "x-amz-meta-gcb-m" to b64(MessageDigest.getInstance("SHA-256").digest("vectors meta".toByteArray()).copyOf(16))),
                sha(ByteArray(99) { it.toByte() }),
            ),
            Header(
                "ListObjectsV2 with a continuation", app, "fixture", "us-west-004", d26, "GET", "/my.bucket",
                listOf("list-type" to "2", "prefix" to "my photos/x/", "max-keys" to "1000", "continuation-token" to "1/abc+def="), listOf("Host" to b2), empty,
            ),
            Header("spaces in a header value", app, "fixture", "us-west-004", d26, "HEAD", "/my.bucket/k", emptyList(), listOf("Host" to b2, "X-Amz-Meta-A" to "  a   b  c "), empty),
        )
        val presigned = listOf(
            Presign("the presigned GET of the documentation", doc, "aws-example", "us-east-1", d13, aws, "/test.txt", 86_400),
            Presign("path style, a dotted bucket, a space, a week", python, "aws-example", "us-west-004", d26, b2, "/my.bucket/my photos/s/0123456789abcdef0123456789abcdef", 604_800),
            Presign("a plus, a tilde, spaces and other letters", python, "aws-example", "us-west-004", d26, b2, "/my.bucket/Fotos été/a+b~c d/s/0123456789abcdef0123456789abcdef", 3600),
            Presign("one second", app, "fixture", "us-west-004", d26, b2, "/my.bucket/Été/s/${id64.take(32)}", 1),
            Presign("seven days and a percent sign", app, "fixture", "us-west-004", d26, b2, "/my.bucket/50% off*/t/x", 604_800),
        )
        return linkedMapOf(
            // The committed vector's own text (vectors/ never changes), so it keeps the module's name of the day it was made.
            "about" to "Made by VectorsTest (cloudcore/src/test) with the app's SigV4. A signer's id and value are lists of parts: join them. url is the presigned address in base64url.",
            "signers" to signers.mapValues { (_, v) -> linkedMapOf("id" to v.first, "value" to v.second) },
            "header" to header.map { h ->
                val s = SigV4.sign(credentials(h.signer), h.region, h.method, h.path, h.query, linkedMapOf(*h.headers.toTypedArray()), h.payload, h.date)
                linkedMapOf(
                    "name" to h.name, "from" to h.from, "signer" to h.signer, "region" to h.region, "date" to h.date, "method" to h.method, "path" to h.path,
                    "query" to h.query.map { listOf(it.first, it.second) }, "headers" to h.headers.map { listOf(it.first, it.second) }, "payload" to h.payload,
                    "signedHeaders" to s.signedHeaders, "signature" to s.signature,
                )
            },
            "presigned" to presigned.map { p ->
                val s = SigV4.presignPath(credentials(p.signer), p.region, p.host, p.path, p.date, p.expires)
                linkedMapOf(
                    "name" to p.name, "from" to p.from, "signer" to p.signer, "region" to p.region, "date" to p.date, "host" to p.host, "path" to p.path,
                    "expires" to p.expires, "signature" to s.signature, "url" to b64(s.url.toByteArray()),
                )
            },
        )
    }

    private fun cloud(raw: ByteArray): CloudCode = CloudCode::class.java.getDeclaredConstructor(ByteArray::class.java).also { it.isAccessible = true }.newInstance(raw)

    private fun vault(raw: ByteArray): RecoveryCode = RecoveryCode.generate(object : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            raw.copyInto(bytes)
        }
    })

    /** What the app's parser says of [text]: the verdict every port must give. */
    private fun verdict(text: String): Map<String, Any?> = when (val p = CloudCode.parse(text)) {
        is CloudCode.Parsed.Ok -> linkedMapOf("text" to text, "raw" to CloudKeys.hex(p.code.secret))
        is CloudCode.Parsed.WrongLength -> linkedMapOf("text" to text, "why" to "length", "count" to p.characters)
        is CloudCode.Parsed.BadCharacter -> linkedMapOf("text" to text, "why" to "character", "char" to p.char.toString())
        CloudCode.Parsed.BadChecksum -> linkedMapOf("text" to text, "why" to "checksum")
        CloudCode.Parsed.VaultCode -> linkedMapOf("text" to text, "why" to "vault")
    }

    private fun codes(): Map<String, Any?> {
        val raws = listOf(ByteArray(16), ByteArray(16) { -1 }, ByteArray(16) { it.toByte() }, MessageDigest.getInstance("SHA-256").digest("vectors code".toByteArray()).copyOf(16))
        val texts = raws.map { cloud(it).text }
        val c = texts.last()
        val g = c.split('-')
        val forgiving = listOf(c.lowercase(), c.replace('-', ' '), c.replace("-", ""), g.chunked(2).joinToString("\r\n") { it.joinToString("-") }, " \t$c\r\n", "\r$c\r")
        val typed = (texts.map { it.lowercase().replace('0', 'o').replace('1', 'l') } + texts.map { it.replace('1', 'I') } + forgiving).filter { it !in texts }.distinct()
        val mistyped = c.toCharArray().also { it[3] = if (it[3] == 'A') 'B' else 'A' }.concatToString()
        val v = vault(raws.last()).text
        // Not here: a Vault code pasted with a line end. The app and the iPhone call it mistyped (the Vault's parser keeps a `\r`), the viewer a Vault code.
        val refused = listOf(mistyped, "ABCDE", "", "!$c", "U" + c.drop(1), "ı" + c.drop(1), "ſ" + c.drop(1), "ﬁ" + c.drop(1), "é_", v, v.lowercase())
        val read = typed.map(::verdict)
        check(read.all { it.containsKey("raw") }) { "every typing is read" }
        return linkedMapOf(
            // The committed vector's own text (vectors/ never changes), so it keeps the module's name of the day it was made.
            "about" to "Made by VectorsTest (cloudcore/src/test) with the app's CloudCode and the Vault's RecoveryCode. raw is the 16-byte secret in hex.",
            "alphabet" to RecoveryCode.ALPHABET,
            "codes" to raws.mapIndexed { i, raw -> linkedMapOf("raw" to CloudKeys.hex(raw), "text" to texts[i], "vault" to vault(raw).text) },
            "typed" to read,
            "refused" to refused.map(::verdict).also { r -> check(r.none { it.containsKey("raw") }) { "every refusal is refused" } },
        )
    }
}
