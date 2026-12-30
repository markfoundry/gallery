package com.markfoundry.sealedbucket.backup.cloud.share

import com.markfoundry.sealedbucket.backup.cloud.share.ShareManifest.Read
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The manifest's JSON (docs/WEB_SHARING.md section 3): written in one fixed order, read with the strict rules, and every refusal. */
class ShareManifestTest {
    private val idA = "a".repeat(64)
    private val idB = "b".repeat(63) + "c"
    private fun key(n: Int) = ByteArray(32) { (n + it).toByte() }
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun url(name: String) = "https://h.example/bkt/phone/$name"

    private fun items(tier: ShareTier) = listOf(
        ShareManifest.Item(idA, "IMG_1.jpg", "image/jpeg", 1234, 4000, 3000, 1_700_000_000_000, key(1), key(2), if (tier == ShareTier.PRESIGNED) ShareManifest.Urls(url("o/$idA"), url("t/$idA")) else null),
        ShareManifest.Item(idB, "clip.mp4", "video/mp4", 99, 0, 0, 0, key(3), null, if (tier == ShareTier.PRESIGNED) ShareManifest.Urls(url("o/$idB"), null) else null),
    )

    private fun read(text: String, tier: ShareTier = ShareTier.SERVICE) = ShareManifest.read(text.toByteArray(Charsets.UTF_8), tier)

    private fun damaged(what: String, text: String, tier: ShareTier = ShareTier.SERVICE) = assertSame(what, Read.Damaged, read(text, tier))

    /** A tier 2 manifest of one item, with [item] the fields of that item in place of the usual ones and [top] those of the top. */
    private fun one(item: String = "\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,\"k\":\"${b64(key(1))}\"", top: String = "\"sv\":1,\"c\":5,\"e\":0") = "{$top,\"i\":[{$item}]}"

    @Test
    fun theTextIsWrittenInOneFixedOrder() {
        val m = ShareManifest(1_700_000_000_000, 1_700_086_400_000, "Trip", items(ShareTier.PRESIGNED).take(1))
        assertEquals(
            "{\"sv\":1,\"c\":1700000000000,\"e\":1700086400000,\"title\":\"Trip\",\"i\":[{\"id\":\"$idA\",\"n\":\"IMG_1.jpg\",\"m\":\"image/jpeg\",\"s\":1234,\"w\":4000,\"h\":3000," +
                "\"dt\":1700000000000,\"k\":\"${b64(key(1))}\",\"tk\":\"${b64(key(2))}\",\"u\":{\"o\":\"${url("o/$idA")}\",\"th\":\"${url("t/$idA")}\"}}]}",
            String(m.toBytes(), Charsets.UTF_8),
        )
        assertEquals("no title, no thumbnail, no addresses: the fields are left out", "{\"sv\":1,\"c\":5,\"e\":0,\"i\":[{\"id\":\"$idB\",\"n\":\"clip.mp4\",\"m\":\"video/mp4\",\"s\":99,\"w\":0,\"h\":0,\"dt\":0,\"k\":\"${b64(key(3))}\"}]}", String(ShareManifest(5, 0, null, items(ShareTier.SERVICE).drop(1)).toBytes()))
    }

    @Test
    fun aManifestHoldsExactlyTheDocumentedKeysAndNothingOfTheIndex() {
        // The keys of every object of the JSON, gathered by walking it: the top, each item and its addresses.
        fun keys(o: org.json.JSONObject): Set<String> = o.keys().asSequence().toSet()
        for (tier in ShareTier.entries) {
            val text = String(ShareManifest(1, 2, "A title", items(tier)).toBytes(), Charsets.UTF_8)
            val top = org.json.JSONObject(text)
            assertEquals(ShareManifest.TOP_KEYS, keys(top))
            val list = top.getJSONArray("i")
            val itemKeys = (0 until list.length()).flatMap { keys(list.getJSONObject(it)) }.toSet()
            assertEquals(if (tier == ShareTier.PRESIGNED) ShareManifest.ITEM_KEYS else ShareManifest.ITEM_KEYS - "u", itemKeys)
            if (tier == ShareTier.PRESIGNED) assertEquals(ShareManifest.URL_KEYS, (0 until list.length()).flatMap { keys(list.getJSONObject(it).getJSONObject("u")) }.toSet())
            // None of the index's letters: no "d" (a folder there), no "t" (a date there), no "p", "mod", "at", "h256" or "v".
            for (k in listOf("\"d\":", "\"t\":", "\"p\":", "\"mod\":", "\"at\":", "\"h256\":", "\"v\":")) assertFalse("$k in $text", k in text)
        }
        assertEquals(setOf("sv", "c", "e", "title", "i"), ShareManifest.TOP_KEYS)
        assertEquals(setOf("id", "n", "m", "s", "w", "h", "dt", "k", "tk", "u"), ShareManifest.ITEM_KEYS)
        assertEquals(setOf("o", "th"), ShareManifest.URL_KEYS)
    }

    @Test
    fun bothTiersReadBackAsTheyWereWritten() {
        for (tier in ShareTier.entries) {
            val bytes = ShareManifest(10, 20, null, items(tier)).toBytes()
            val m = (ShareManifest.read(bytes, tier) as Read.Ok).manifest
            assertEquals(10L, m.createdMs)
            assertEquals(20L, m.endMs)
            assertNull(m.title)
            assertEquals(listOf(idA, idB), m.items.map { it.id })
            assertArrayEquals(key(1), m.items[0].original)
            assertArrayEquals(key(2), m.items[0].thumb)
            assertNull(m.items[1].thumb)
            assertEquals(listOf("IMG_1.jpg", "image/jpeg", 1234L, 4000, 3000, 1_700_000_000_000), m.items[0].let { listOf(it.name, it.mime, it.size, it.width, it.height, it.takenMs) })
            assertEquals(tier == ShareTier.PRESIGNED, m.items.all { it.urls != null })
            assertArrayEquals("the same bytes once more", bytes, m.toBytes())
        }
    }

    @Test
    fun namesWithQuotesBackslashesControlsAndAnyScriptRoundTrip() {
        val name = "a\"b\\c\nd\u0001e é 写真 \uD83D\uDCF7 </script>"
        val m = ShareManifest(1, 0, "t\"\t", listOf(ShareManifest.Item(idA, name, "", 0, 0, 0, 0, key(1), null, null)))
        val text = String(m.toBytes(), Charsets.UTF_8)
        assertTrue(text, "a\\\"b\\\\c\\u000ad\\u0001e é 写真 \uD83D\uDCF7 </script>" in text)
        val back = (ShareManifest.read(m.toBytes(), ShareTier.SERVICE) as Read.Ok).manifest
        assertEquals(name, back.items.single().name)
        assertEquals("t\"\t", back.title)
    }

    @Test
    fun onlyRequiredFieldsAreNeededAndUnknownOnesAreIgnored() {
        val m = (read(one()) as Read.Ok).manifest.items.single()
        assertEquals(listOf("", 0, 0, 0L), listOf(m.mime, m.width, m.height, m.takenMs))
        val extra = one(item = "\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,\"k\":\"${b64(key(1))}\",\"later\":{\"x\":[1,2]}", top = "\"sv\":1,\"c\":5,\"e\":0,\"new\":true")
        assertTrue(read(extra) is Read.Ok)
    }

    @Test
    fun aNullIsNeverAnAbsentFieldButDamage() {
        val base = "\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,\"k\":\"${b64(key(1))}\""
        damaged("a null title", one(top = "\"sv\":1,\"c\":5,\"e\":0,\"title\":null"))
        for (field in listOf("m", "w", "h", "dt", "tk", "u")) damaged("a null $field", one(item = "$base,\"$field\":null"))
        damaged("a null required field", one(item = "\"id\":\"$idA\",\"n\":null,\"s\":1,\"k\":\"${b64(key(1))}\""))
        damaged("a null thumbnail address", one(item = "$base,\"u\":{\"o\":\"${url("o/$idA")}\",\"th\":null}"), ShareTier.PRESIGNED)
        assertTrue("the same text without the nulls reads", read(one(item = base)) is Read.Ok)
    }

    @Test
    fun aNewerVersionIsSaidWhateverElseTheTextHolds() {
        assertSame(Read.Newer, read("{\"sv\":2}"))
        assertSame(Read.Newer, read("{\"sv\":2,\"i\":\"not a list\",\"c\":\"x\"}"))
        damaged("version 0", one(top = "\"sv\":0,\"c\":5,\"e\":0"))
        damaged("no version", one(top = "\"c\":5,\"e\":0"))
        damaged("a version that is text", one(top = "\"sv\":\"1\",\"c\":5,\"e\":0"))
        damaged("a version that is a fraction", one(top = "\"sv\":1.0,\"c\":5,\"e\":0"))
    }

    @Test
    fun onlyStrictJsonAndUtf8AreRead() {
        val good = one()
        assertTrue(read(good) is Read.Ok)
        damaged("a key twice", good.replace("\"c\":5", "\"c\":5,\"c\":6"))
        damaged("a key twice, spelled another way", good.replace("\"c\":5", "\"c\":5,\"\\u0063\":6"))
        damaged("a key twice inside an item", good.replace("\"s\":1", "\"s\":1,\"s\":2"))
        damaged("a byte order mark", "\uFEFF" + good)
        damaged("a leading zero", good.replace("\"c\":5", "\"c\":05"))
        damaged("a comment", good.replace("{\"sv\"", "{/*x*/\"sv\""))
        damaged("a single-quoted string", good.replace("\"a.jpg\"", "'a.jpg'"))
        damaged("trailing text", "$good x")
        damaged("an array at the top", "[$good]")
        assertSame("bytes that are not UTF-8", Read.Damaged, ShareManifest.read(good.toByteArray() + byteArrayOf(0xC0.toByte(), 0x80.toByte()), ShareTier.SERVICE))
        val deep = "[".repeat(16) + "]".repeat(16)
        damaged("nested past the limit", good.replace("\"e\":0", "\"e\":0,\"x\":$deep"))
    }

    @Test
    fun typesAreCheckedAndNeverCoerced() {
        val k = "\"k\":\"${b64(key(1))}\""
        val base = "\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,$k"
        for ((what, item) in mapOf(
            "a size that is text" to base.replace("\"s\":1", "\"s\":\"1\""),
            "a size that is a fraction" to base.replace("\"s\":1", "\"s\":5.5"),
            "a size with an exponent" to base.replace("\"s\":1", "\"s\":1e2"),
            "a negative size" to base.replace("\"s\":1", "\"s\":-1"),
            "a size past a Long" to base.replace("\"s\":1", "\"s\":99999999999999999999"),
            "a name that is a number" to base.replace("\"a.jpg\"", "5"),
            "a name that is null" to base.replace("\"a.jpg\"", "null"),
            "no name" to base.replace("\"n\":\"a.jpg\",", ""),
            "no size" to base.replace("\"s\":1,", ""),
            "no key" to base.replace(",$k", ""),
            "a width past an Int" to "$base,\"w\":2147483648",
            "a date that is text" to "$base,\"dt\":\"0\"",
            "a type that is a number" to "$base,\"m\":1",
            "an upper-case id" to base.replace(idA, idA.uppercase()),
            "a short id" to base.replace(idA, idA.drop(1)),
            "a key of 31 bytes" to base.replace(b64(key(1)), b64(key(1).copyOf(31))),
            "a key with padding" to base.replace(b64(key(1)), b64(key(1)) + "="),
            "a key in base64, not base64url" to base.replace(b64(key(1)), Base64.getEncoder().withoutPadding().encodeToString(ByteArray(32) { -1 })),
            "a thumbnail key that is not one" to "$base,\"tk\":\"xyz\"",
            "a key that is not the canonical spelling" to base.replace(b64(key(1)), b64(key(1)).dropLast(1) + (b64(key(1)).last() + 1)),
        )) damaged(what, one(item = item))
        damaged("a created time that is text", one(top = "\"sv\":1,\"c\":\"5\",\"e\":0"))
        damaged("a negative end", one(top = "\"sv\":1,\"c\":5,\"e\":-1"))
        damaged("no end", one(top = "\"sv\":1,\"c\":5"))
        damaged("items that are not a list", "{\"sv\":1,\"c\":5,\"e\":0,\"i\":{}}")
        damaged("an item that is not an object", "{\"sv\":1,\"c\":5,\"e\":0,\"i\":[1]}")
        damaged("no items", "{\"sv\":1,\"c\":5,\"e\":0,\"i\":[]}")
        damaged("a title that is a number", one(top = "\"sv\":1,\"c\":5,\"e\":0,\"title\":1"))
    }

    @Test
    fun anItemIsListedOnce() {
        val item = "{\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,\"k\":\"${b64(key(1))}\"}"
        damaged("twice", "{\"sv\":1,\"c\":5,\"e\":0,\"i\":[$item,$item]}")
    }

    @Test
    fun theAddressesAreThoseOfTheTierAndNameTheItemsOwnObjects() {
        val keys = "\"k\":\"${b64(key(1))}\",\"tk\":\"${b64(key(2))}\""
        fun item(u: String?) = "\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,$keys" + (u?.let { ",\"u\":$it" } ?: "")
        val good = "{\"o\":\"${url("o/$idA")}\",\"th\":\"${url("t/$idA")}\"}"
        assertTrue(read(one(item = item(good)), ShareTier.PRESIGNED) is Read.Ok)
        damaged("tier 1 without addresses", one(item = item(null)), ShareTier.PRESIGNED)
        damaged("tier 2 with addresses", one(item = item(good)), ShareTier.SERVICE)
        for ((what, u) in mapOf(
            "addresses that are not an object" to "\"${url("o/$idA")}\"",
            "no original's address" to "{\"th\":\"${url("t/$idA")}\"}",
            "no thumbnail's address with a thumbnail key" to "{\"o\":\"${url("o/$idA")}\"}",
            "plain http" to good.replace("https://", "http://"),
            "another item's object" to good.replace("o/$idA", "o/$idB"),
            "the thumbnail's address for the original" to good.replace("o/$idA", "t/$idA"),
            "a name that only ends the same" to good.replace("phone/o/$idA", "phone/xo/$idA"),
            "an address with a user" to good.replace("https://h.example", "https://u@h.example"),
            "an address with a fragment" to good.replace("o/$idA\"", "o/$idA#x\""),
            "an address that is a number" to "{\"o\":1,\"th\":\"${url("t/$idA")}\"}",
        )) damaged(what, one(item = item(u)), ShareTier.PRESIGNED)
        val noThumb = "\"id\":\"$idA\",\"n\":\"a.jpg\",\"s\":1,\"k\":\"${b64(key(1))}\",\"u\":$good"
        damaged("a thumbnail's address without its key", one(item = noThumb), ShareTier.PRESIGNED)
        val query = good.replace("o/$idA\"", "o/$idA?X-Amz-Expires=60\"")
        assertTrue("a query after the name is fine", read(one(item = item(query)), ShareTier.PRESIGNED) is Read.Ok)
    }

    @Test
    fun theCapsAreFiveHundredItemsAndEightMebibytes() {
        fun many(n: Int) = ShareManifest(1, 0, null, (0 until n).map { ShareManifest.Item("%064x".format(it), "n", "", 0, 0, 0, 0, key(it), null, null) })
        assertTrue(ShareManifest.read(many(500).toBytes(), ShareTier.SERVICE) is Read.Ok)
        val over = String(many(500).toBytes()).replace("]}", ",{\"id\":\"${"f".repeat(64)}\",\"n\":\"n\",\"s\":0,\"k\":\"${b64(key(9))}\"}]}")
        damaged("501 items", over)
        for (n in listOf(0, 501)) {
            try {
                many(n).toBytes()
                fail("$n items were written")
            } catch (_: IllegalArgumentException) {
            }
        }
        val long = one(item = "\"id\":\"$idA\",\"n\":\"${"x".repeat(ShareSeal.MAX_PLAIN)}\",\"s\":1,\"k\":\"${b64(key(1))}\"")
        damaged("past 8 MiB", long)
        try {
            ShareManifest(1, 0, null, listOf(ShareManifest.Item(idA, "x".repeat(ShareSeal.MAX_PLAIN), "", 0, 0, 0, 0, key(1), null, null))).toBytes()
            fail("a manifest past 8 MiB was written")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun wipingZeroesEveryKeyAndPrintingShowsNone() {
        val m = ShareManifest(1, 0, null, items(ShareTier.SERVICE))
        assertTrue("hidden" in m.items[0].toString())
        m.wipe()
        assertTrue(m.items.all { i -> i.original.all { it == 0.toByte() } && (i.thumb?.all { it == 0.toByte() } ?: true) })
    }
}
