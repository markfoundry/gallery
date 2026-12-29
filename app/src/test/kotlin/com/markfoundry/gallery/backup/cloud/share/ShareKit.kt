package com.markfoundry.gallery.backup.cloud.share

import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.CloudRig
import com.markfoundry.gallery.backup.cloud.CloudSeal
import com.markfoundry.gallery.backup.cloud.OpeningInputStream
import com.markfoundry.gallery.backup.cloud.SealingOutputStream
import com.markfoundry.gallery.backup.cloud.library.LibraryKit
import com.markfoundry.gallery.net.FakeS3Server.Stored
import com.markfoundry.gallery.net.PlainGet
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random

/** Items in a fake bucket as a backup run seals them, a fake share service, and the viewer's side of opening a share (for the share tests). */
internal object ShareKit {
    /** The entry of item [n] and its sealed original and (when [thumb]) thumbnail, put straight into [rig]'s bucket. Returns the entry and the plaintexts. */
    class Item(val entry: CloudEntry, val plain: ByteArray, val thumb: ByteArray?)

    fun put(rig: CloudRig, n: Int, size: Int = 3000, mime: String = "image/jpeg", thumb: Boolean = true): Item {
        val rnd = Random(n.toLong())
        val plain = ByteArray(size).also(rnd::nextBytes)
        val small = if (thumb) ByteArray(700 + n).also(rnd::nextBytes) else null
        val entry = LibraryKit.entry(n, size = size.toLong(), mime = mime, thumbnail = thumb, name = "IMG_$n.jpg", folder = "DCIM/Camera/")
        val id = CloudKeys.fromHex(entry.id)!!
        val fresh = CloudFormat.fresh(rig.master, CloudFormat.KIND_ORIGINAL, id)
        val out = ByteArrayOutputStream()
        SealingOutputStream(out, fresh.key, fresh.header, id, CloudFormat.sealMeta(rig.master, id, fresh.header, entry.blockJson()), CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL), size.toLong()).apply {
            write(plain)
            finishStream()
        }
        rig.server.objects[rig.prefix + "o/${entry.id}"] = Stored(out.toByteArray(), emptyMap())
        small?.let { rig.server.objects[rig.prefix + "t/${entry.id}"] = Stored(CloudSeal.seal(rig.master, CloudFormat.KIND_THUMB, id, it), emptyMap()) }
        return Item(entry, plain, small)
    }

    /** A share service that keeps what it was asked, and fails or stops a test's way. */
    class Registrar(override val host: String = "share.example") : ShareRegistrar {
        class Made(val id: ShareId, val expMs: Long, val keys: List<String>)

        val made = java.util.concurrent.CopyOnWriteArrayList<Made>()
        val cancelled = java.util.concurrent.CopyOnWriteArrayList<ShareId>()
        var cancelAlls = 0

        /** Thrown by the next registration (after it is kept, when [kept] is set: a registration whose answer was lost). */
        @Volatile var fail: IOException? = null
        @Volatile var kept = false
        @Volatile var onRegister: () -> Unit = {}
        @Volatile var onCancel: () -> Unit = {}

        override fun register(id: ShareId, expMs: Long, keys: List<String>) {
            onRegister()
            fail?.let {
                fail = null
                if (kept) made += Made(id, expMs, keys)
                throw it
            }
            made += Made(id, expMs, keys)
        }

        override fun cancel(id: ShareId) {
            onCancel()
            cancelled += id
        }

        override fun cancelAll() {
            cancelAlls++
        }
    }

    /** What the viewer does with a manifest's item: the original's bytes, read from [url] with ranged GETs and opened with `K_o` alone. */
    fun openOriginal(url: String, item: ShareManifest.Item): ByteArray {
        val length = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, item.size)
        val a = PlainGet.get(url, range = "bytes=0-${length - 1}")
        check(a.code == 206 && a.contentRange == "bytes 0-${length - 1}/$length") { "not the range: ${a.code} ${a.contentRange}" }
        val id = CloudKeys.fromHex(item.id)!!
        val start = CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)
        return OpeningInputStream(ByteArrayInputStream(a.body, start, a.body.size - start), item.original, a.body.copyOf(CloudFormat.HEADER), id, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)).readBytes()
    }

    /** The thumbnail's bytes, read from [url] whole and opened with `K_t` alone. */
    fun openThumb(url: String, item: ShareManifest.Item): ByteArray {
        val a = PlainGet.get(url)
        check(a.code == 200) { "not read: ${a.code}" }
        return OpeningInputStream(ByteArrayInputStream(a.body, CloudFormat.HEADER, a.body.size - CloudFormat.HEADER), item.thumb!!, a.body.copyOf(CloudFormat.HEADER), CloudKeys.fromHex(item.id)!!, CloudFormat.chunkSize(CloudFormat.KIND_THUMB)).readBytes()
    }
}
