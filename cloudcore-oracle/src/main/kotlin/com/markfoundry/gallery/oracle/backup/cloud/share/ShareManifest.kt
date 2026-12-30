package com.markfoundry.gallery.oracle.backup.cloud.share

import com.markfoundry.gallery.oracle.backup.cloud.StrictJson
import com.markfoundry.gallery.oracle.backup.cloud.Utf8
import com.markfoundry.gallery.oracle.net.ShareAddress
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The plaintext of a share manifest (docs/WEB_SHARING.md section 3): one strict JSON object, at most [MAX_ITEMS] items and [ShareSeal.MAX_PLAIN] bytes.
 * [endMs] 0 is "no end". Written by hand in one fixed order of fields, so the bytes are the same on every platform (the viewer's fixtures compare them), and
 * with exactly the documented keys ([TOP_KEYS], [ITEM_KEYS], [URL_KEYS]): the letters are not the index's (`d` is a folder there), and no folder or `p` is ever written.
 * Read with the rules of `CLOUD_BACKUP.md` section 5: strict JSON and UTF-8, types checked and never coerced, unknown fields ignored, `sv` above 1 is a newer link.
 */
class ShareManifest(val createdMs: Long, val endMs: Long, val title: String?, val items: List<Item>) {
    /**
     * One shared file: what the viewer shows (name, type, size, dimensions, date taken) and the two keys it opens it with. [original] is `K_o` and [thumb] is
     * `K_t` (32 bytes each; no thumbnail, no `K_t`); [urls] are the presigned addresses of tier 1 (none in tier 2). [toString] says nothing of the keys.
     */
    class Item(
        val id: String,
        val name: String,
        val mime: String,
        val size: Long,
        val width: Int,
        val height: Int,
        val takenMs: Long,
        val original: ByteArray,
        val thumb: ByteArray?,
        val urls: Urls?,
    ) {
        override fun toString(): String = "Item(hidden)"
    }

    /** The presigned addresses of `o/<id>` and, with a thumbnail, `t/<id>`. */
    class Urls(val original: String, val thumb: String?)

    /** Zeroes the keys this manifest holds (once it is sealed; the JSON text it was written as is a `String` and cannot be). */
    fun wipe() {
        for (i in items) {
            i.original.fill(0)
            i.thumb?.fill(0)
        }
    }

    /** The JSON as UTF-8, fields in a fixed order. Refuses what a reader would refuse (no items, too many, too long). */
    fun toBytes(): ByteArray {
        require(items.size in 1..MAX_ITEMS && endMs >= 0)
        val out = StringBuilder()
        out.append("{\"sv\":").append(VERSION).append(",\"c\":").append(createdMs).append(",\"e\":").append(endMs)
        title?.let { out.append(",\"title\":").string(it) }
        out.append(",\"i\":[")
        for ((n, i) in items.withIndex()) {
            if (n > 0) out.append(',')
            out.append("{\"id\":").string(i.id).append(",\"n\":").string(i.name).append(",\"m\":").string(i.mime)
            out.append(",\"s\":").append(i.size).append(",\"w\":").append(i.width).append(",\"h\":").append(i.height).append(",\"dt\":").append(i.takenMs)
            out.append(",\"k\":").string(ShareText.b64(i.original))
            i.thumb?.let { out.append(",\"tk\":").string(ShareText.b64(it)) }
            i.urls?.let { u ->
                out.append(",\"u\":{\"o\":").string(u.original)
                u.thumb?.let { out.append(",\"th\":").string(it) }
                out.append('}')
            }
            out.append('}')
        }
        out.append("]}")
        return out.toString().toByteArray(Charsets.UTF_8).also { require(it.size <= ShareSeal.MAX_PLAIN) { "too long for a manifest" } }
    }

    /** What reading a manifest found. */
    sealed interface Read {
        class Ok(val manifest: ShareManifest) : Read

        /** `sv` above 1: "this link was made by a newer version". */
        data object Newer : Read

        /** Not a manifest this version writes: not strict JSON or UTF-8, a field missing or of the wrong type, over the caps, or not of the link's tier. */
        data object Damaged : Read
    }

    companion object {
        const val VERSION = 1
        const val MAX_ITEMS = 500

        /** The longest optional title, in characters (the sheet's field holds no more): with 500 items it keeps a manifest far below 8 MiB. */
        const val MAX_TITLE = 200

        /** Every key a manifest is written with, at the top, in an item and in its addresses. */
        val TOP_KEYS = setOf("sv", "c", "e", "title", "i")
        val ITEM_KEYS = setOf("id", "n", "m", "s", "w", "h", "dt", "k", "tk", "u")
        val URL_KEYS = setOf("o", "th")

        private class Bad : Exception()

        /**
         * The manifest in [plain], for a link of [tier]: tier 1 needs the addresses (`u`) on every item, tier 2 on none. An item's addresses must be https and
         * name its own objects (`.../o/<id>`, and `.../t/<id>` exactly when it has a thumbnail's key). Item ids are 64 lower-case hex, each once.
         */
        fun read(plain: ByteArray, tier: ShareTier): Read = try {
            if (plain.size > ShareSeal.MAX_PLAIN) throw Bad()
            val text = Utf8.strict(plain) ?: throw Bad()
            if (!StrictJson.isValid(text)) throw Bad()
            val o = JSONObject(text)
            val sv = o.whole("sv") ?: throw Bad()
            when {
                sv > VERSION -> Read.Newer
                sv < VERSION -> Read.Damaged
                else -> Read.Ok(manifestOf(o, tier))
            }
        } catch (_: Bad) {
            Read.Damaged
        } catch (_: JSONException) {
            Read.Damaged
        }

        private fun manifestOf(o: JSONObject, tier: ShareTier): ShareManifest {
            val list = o.opt("i") as? JSONArray ?: throw Bad()
            if (list.length() !in 1..MAX_ITEMS) throw Bad()
            val items = (0 until list.length()).map { itemOf(list.opt(it) as? JSONObject ?: throw Bad(), tier) }
            if (items.map { it.id }.toSet().size != items.size) throw Bad()
            return ShareManifest(o.whole("c") ?: throw Bad(), o.whole("e")?.takeIf { it >= 0 } ?: throw Bad(), o.text("title"), items)
        }

        private fun itemOf(o: JSONObject, tier: ShareTier): Item {
            val id = o.text("id")?.takeIf(::isId) ?: throw Bad()
            val thumb = o.text("tk")?.let { ShareText.key(it) ?: throw Bad() }
            val urls = when (val u = o.opt("u")) {
                null -> null
                is JSONObject -> Urls(
                    u.text("o")?.takeIf { ShareAddress.isObjectUrl(it, "o/$id") } ?: throw Bad(),
                    u.text("th")?.also { if (!ShareAddress.isObjectUrl(it, "t/$id")) throw Bad() },
                )
                else -> throw Bad()
            }
            if ((urls != null) != (tier == ShareTier.PRESIGNED) || (urls != null && (urls.thumb != null) != (thumb != null))) throw Bad()
            return Item(
                id = id,
                name = o.text("n") ?: throw Bad(),
                mime = o.text("m").orEmpty(),
                size = o.whole("s")?.takeIf { it >= 0 } ?: throw Bad(),
                width = o.small("w") ?: 0,
                height = o.small("h") ?: 0,
                takenMs = o.whole("dt") ?: 0L,
                original = o.text("k")?.let(ShareText::key) ?: throw Bad(),
                thumb = thumb,
                urls = urls,
            )
        }

        /** Types are looked at, never coerced (Android's `org.json` turns a number into a string, and its numbers may be `Int`, `Long` or `Double`). */
        private fun JSONObject.text(key: String): String? = when (val x = opt(key)) {
            null -> null
            is String -> x
            else -> throw Bad()
        }

        private fun JSONObject.whole(key: String): Long? = when (val x = opt(key)) {
            null -> null
            is Int -> x.toLong()
            is Long -> x
            else -> throw Bad()
        }

        private fun JSONObject.small(key: String): Int? = whole(key)?.also { if (it !in Int.MIN_VALUE..Int.MAX_VALUE) throw Bad() }?.toInt()

        private fun isId(text: String) = text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' }

        /** [text] as a JSON string: `"` and `\` escaped, control characters as `\u00XX`, everything else as it is (UTF-8). */
        private fun StringBuilder.string(text: String): StringBuilder {
            append('"')
            for (c in text) {
                when {
                    c == '"' -> append("\\\"")
                    c == '\\' -> append("\\\\")
                    c < ' ' -> append("\\u00").append("0123456789abcdef"[c.code shr 4]).append("0123456789abcdef"[c.code and 15])
                    else -> append(c)
                }
            }
            return append('"')
        }
    }
}
