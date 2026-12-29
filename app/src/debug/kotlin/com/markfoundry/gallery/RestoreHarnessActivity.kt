package com.markfoundry.gallery

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.backup.BackupEngine
import com.markfoundry.gallery.backup.BackupRunning
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.KeyedTarget
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.TargetEntry
import com.markfoundry.gallery.backup.TargetFile
import com.markfoundry.gallery.backup.cloud.CloudEntry
import com.markfoundry.gallery.backup.cloud.CloudFormat
import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.backup.cloud.HarnessKit
import com.markfoundry.gallery.backup.cloud.SealingOutputStream
import com.markfoundry.gallery.backup.cloud.Utf8
import com.markfoundry.gallery.backup.cloud.library.ChunkedObject
import com.markfoundry.gallery.backup.cloud.library.CloudChunks
import com.markfoundry.gallery.backup.cloud.library.CloudReader
import com.markfoundry.gallery.backup.cloud.library.OpenWhy
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.BucketReader
import com.markfoundry.gallery.backup.cloud.restore.LedgerOf
import com.markfoundry.gallery.backup.cloud.restore.RestoreEngine
import com.markfoundry.gallery.backup.cloud.restore.RestoreList
import com.markfoundry.gallery.backup.cloud.restore.RestoreOpen
import com.markfoundry.gallery.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.cloud.restore.RestoreSession
import com.markfoundry.gallery.backup.cloud.restore.RestoreWiring
import com.markfoundry.gallery.backup.cloud.restore.RowState
import com.markfoundry.gallery.backup.cloud.restore.View
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.domain.BackupArrangement
import com.markfoundry.gallery.log.AppLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import kotlin.concurrent.thread
import kotlin.random.Random
import org.json.JSONArray

/**
 * Debug builds only: the emulator checks of the restore (docs/CLOUD_BACKUP.md section 13.4), with **no network**. Synthetic photos and a video are
 * sealed with the real format (`CloudFormat`, `SealingOutputStream`) into files of the app's own (`files/rh/o/`), read back by [LocalBucket] (the
 * same primitives `CloudChunks` uses, no client, no gateway), and restored by the **real** [RestoreEngine] through the **real** [AndroidRestorePhone]
 * into the emulator's MediaStore. Start it from adb (the manifest entry needs DUMP, which only the shell holds):
 * `adb shell am start -n com.markfoundry.gallery/.RestoreHarnessActivity --es probe <probe>` and read logcat tag `RestoreHarness`. Every name it
 * makes starts with `rh_`, every row is this app's own, and `cleanup` deletes exactly those. Probes:
 * - `seed`: the synthetic files, their sealed objects and list, two library files of its own (a clash of name, the same photo), a fresh queue;
 * - `run`: the queue as far as it goes; `report`: each row as MediaStore holds it, before and after a rescan, and the queue;
 * - `big`: a 16 MB file restored slowly (one chunk a window, synced every 2 chunks) to be killed part way; `resume`: the same queue again, after the kill;
 * - `item4`: the real backup engine over the harness's files with a target that counts what it would upload;
 * - `views`: the same photo read plainly, as the original and through the redacted view (location tags);
 * - `noroom`: an item larger than the free space; `worker`, `workerstop`: the real worker over [LocalBucket]; `cleanup`.
 */
class RestoreHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val probe = intent.getStringExtra("probe") ?: "report"
        val app = applicationContext
        thread(name = "restore-harness") {
            try {
                Log.i(TAG, "probe $probe: start, pid ${android.os.Process.myPid()}")
                when (probe) {
                    "seed" -> seed(app)
                    "run" -> run(app, queueOf(app), LocalBucket(dir(app)))
                    "report" -> report(app)
                    "big" -> big(app)
                    "resume" -> resume(app)
                    "item4" -> item4(app)
                    "views" -> views(app)
                    "noroom" -> noRoom(app)
                    "worker" -> worker(app)
                    "workerstop" -> RestoreScheduler.stop(app)
                    "workerstate" -> workerState(app)
                    "cleanup" -> cleanup(app)
                    "clashcheck" -> clashCheck(app)
                    "datefix" -> dateFix(app)
                    else -> Log.w(TAG, "probe $probe: unknown")
                }
                Log.i(TAG, "probe $probe: end")
            } catch (e: Throwable) {
                Log.e(TAG, "probe $probe: threw", e)
            }
            runOnUiThread { finish() }
        }
    }

    // ------------------------------------------------------------------------------------------------------------- the bucket

    /** The sealed objects of the harness, read back with the primitives `CloudChunks` uses. [delayMs] before each window (to kill part way). */
    class LocalBucket(private val dir: File, private val delayMs: Long = 0) : BucketReader {
        var windows = 0
        private val cache = HashMap<String, ByteArray>()

        private fun bytes(id: String): ByteArray = cache.getOrPut(id) { File(dir, "o/$id").takeIf { it.isFile }?.readBytes() ?: throw IOException("no such object") }

        override fun check(): CloudReader.RepoCheck = CloudReader.RepoCheck.Ok(keyObjectMissing = false)

        override fun gate(allowMetered: Boolean): OpenWhy? = null

        override fun head(id: String, listedSize: Long): ChunkedObject {
            val b = bytes(id)
            val idb = CloudKeys.fromHex(id)!!
            val header = b.copyOf(CloudFormat.HEADER)
            val salt = CloudFormat.parseHeader(header, CloudFormat.KIND_ORIGINAL)
            val json = master().let { m -> CloudFormat.openMeta(m, idb, b.copyOf(CloudChunks.HEAD)).also { m.fill(0) } }
            val block = Utf8.strict(json)?.let(CloudEntry::fromJson) ?: throw IOException("the block is not an entry")
            if (block.size != listedSize || block.id != id) throw IOException("the block is another object's")
            return HarnessKit.chunkedObject(id, idb, header, salt, block.size, block)
        }

        override fun window(obj: ChunkedObject, first: Long, count: Int, sink: (index: Long, plain: ByteArray, length: Int) -> Unit) {
            windows++
            if (delayMs > 0) Thread.sleep(delayMs)
            val b = bytes(obj.idHex)
            val kind = CloudFormat.KIND_ORIGINAL
            val last = minOf(obj.chunkCount - 1, first + count - 1)
            val m = master()
            val key = HarnessKit.objectKey(m, kind, HarnessKit.idOf(obj), HarnessKit.saltOf(obj))
            m.fill(0)
            val aad = CloudFormat.aad(HarnessKit.headerOf(obj), HarnessKit.idOf(obj))
            for (i in first..last) {
                val start = CloudFormat.chunkStart(kind, i)
                val size = (minOf(obj.objectLength, start + CloudChunks.CHUNK + CloudFormat.TAG) - start).toInt()
                val plain = CloudFormat.gcm(Cipher.DECRYPT_MODE, key, CloudFormat.nonce(i, i == obj.chunkCount - 1), aad).doFinal(b, start.toInt(), size)
                sink(i, plain, plain.size)
            }
            key.fill(0)
        }
    }

    companion object {
        private const val TAG = "RestoreHarness"
        private const val FOLDER = "Pictures/RestoreHarness/"
        private const val TARGET = "harness:restore"
        private val STAMP = "7".repeat(32)
        private val utc = ZoneId.of("UTC")

        /** The harness's master key: the same after a kill (made from a phrase at run time, never a stored literal). */
        fun master(): ByteArray = MessageDigest.getInstance("SHA-256").digest("restore harness master, emulator only".toByteArray())

        fun dir(c: Context) = File(c.filesDir, "rh").also { File(it, "o").mkdirs() }

        fun idFor(name: String): String = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest("rh id $name".toByteArray()))

        fun sha(b: ByteArray): String = CloudKeys.hex(MessageDigest.getInstance("SHA-256").digest(b))

        fun queueOf(c: Context, name: String = "queue.json") = RestoreQueueFile(File(dir(c), name), STAMP)

        fun entries(c: Context): Map<String, CloudEntry> {
            val f = File(dir(c), "entries.json")
            if (!f.isFile) return emptyMap()
            val a = JSONArray(f.readText())
            return (0 until a.length()).mapNotNull { CloudEntry.fromJson(a.getString(it)) }.associateBy { it.id }
        }

        private fun saveEntries(c: Context, all: Collection<CloudEntry>) {
            File(dir(c), "entries.json").writeText(JSONArray(all.map { it.toJson() }).toString())
        }

        private fun idOf(): (com.markfoundry.gallery.domain.BackupSource) -> String {
            val keys = CloudKeys(master())
            return { s -> CloudKeys.hex(keys.id(s.key, s.sizeBytes, s.modifiedMs)) }
        }

        // --------------------------------------------------------------------------------------------------------- seed

        private fun bitmap(w: Int, h: Int, seed: Int, noise: Boolean = false): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (noise) {
                val r = Random(seed)
                val row = IntArray(w)
                for (y in 0 until h) {
                    for (x in 0 until w) row[x] = Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
                    bmp.setPixels(row, 0, w, 0, y, w, 1)
                }
            } else {
                val canvas = Canvas(bmp)
                canvas.drawColor(Color.rgb(40 * seed % 256, 90, 200 - 20 * seed % 200))
                canvas.drawCircle(w / 2f, h / 2f, h / 3f, Paint().apply { color = Color.WHITE })
            }
            return bmp
        }

        private fun jpeg(c: Context, seed: Int, exifDate: String?, gps: Boolean): ByteArray {
            val f = File(c.cacheDir, "rh_tmp.jpg")
            f.outputStream().use { bitmap(800, 600, seed).compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (exifDate != null || gps) {
                val exif = ExifInterface(f.path)
                exifDate?.let {
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, it)
                    exif.setAttribute(ExifInterface.TAG_DATETIME, it)
                }
                if (gps) exif.setLatLong(51.5007, -0.1246)
                exif.saveAttributes()
            }
            return f.readBytes().also { f.delete() }
        }

        private fun png(seed: Int, w: Int, h: Int, noise: Boolean): ByteArray =
            ByteArrayOutputStream().also { bitmap(w, h, seed, noise).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

        /** A short H.264 MP4 made on the phone (MediaCodec and MediaMuxer); null when the emulator has no encoder. */
        private fun mp4(c: Context): ByteArray? = try {
            val f = File(c.cacheDir, "rh_tmp.mp4")
            val w = 320
            val h = 240
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 400_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 15)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            var sent = 0
            var eos = false
            val info = MediaCodec.BufferInfo()
            val frames = 30
            val until = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < until) {
                if (!eos) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val pts = sent * 1_000_000L / 15
                        if (sent == frames) {
                            codec.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eos = true
                        } else {
                            val img = codec.getInputImage(i)!!
                            for ((p, plane) in img.planes.withIndex()) {
                                val pw = if (p == 0) w else w / 2
                                val ph = if (p == 0) h else h / 2
                                val buf = plane.buffer
                                for (y in 0 until ph) for (x in 0 until pw) {
                                    buf.put(y * plane.rowStride + x * plane.pixelStride, (if (p == 0) (x + y + 4 * sent) and 0xFF else 128).toByte())
                                }
                            }
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, pts, 0)
                            sent++
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && track >= 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            codec.stop()
            codec.release()
            muxer.stop()
            muxer.release()
            f.readBytes().also { f.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "mp4: no video made, ${e.javaClass.simpleName}")
            null
        }

        private fun entry(name: String, folder: String, mime: String, plain: ByteArray, takenMs: Long) = CloudEntry(
            idFor(name), name, folder, mime, plain.size.toLong(), 1_700_000_000_000, takenMs, 0, 0, false, sha(plain), true, 1_700_000_000_000,
        )

        private fun seal(c: Context, e: CloudEntry, plain: ByteArray) {
            val m = master()
            val id = CloudKeys.fromHex(e.id)!!
            val fresh = CloudFormat.fresh(m, CloudFormat.KIND_ORIGINAL, id)
            val block = CloudFormat.sealMeta(m, id, fresh.header, e.blockJson())
            m.fill(0)
            File(dir(c), "o/${e.id}").outputStream().buffered().use { out ->
                SealingOutputStream(out, fresh.key, fresh.header, id, block, CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL), plain.size.toLong()).apply {
                    write(plain)
                    finishStream()
                }
            }
        }

        /** A shown library file of this app's own, written through a hidden row (the harness's own writes, not the port's). */
        private fun libraryFile(c: Context, name: String, folder: String, mime: String, bytes: ByteArray): Long {
            val r = c.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = r.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)!!
            r.openOutputStream(uri, "w")!!.use { it.write(bytes) }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return ContentUris.parseId(uri)
        }

        private fun seed(c: Context) {
            cleanup(c)
            val zone = ZoneId.systemDefault()
            val photo = jpeg(c, 1, "2021:06:15 10:20:30", gps = false)
            val photoTaken = LocalDateTime.of(2021, 6, 15, 10, 20, 30).atZone(zone).toInstant().toEpochMilli()
            val noDate = png(2, 640, 480, noise = false)
            val clash = jpeg(c, 3, "2022:01:01 09:00:00", gps = false)
            val clashOld = jpeg(c, 4, "2018:05:05 05:05:05", gps = false)
            val same = jpeg(c, 5, "2023:07:07 07:07:07", gps = true)
            val refused = jpeg(c, 6, null, gps = false)
            val video = mp4(c)
            val list = ArrayList<Pair<CloudEntry, ByteArray>>()
            list += entry("rh_photo.jpg", FOLDER, "image/jpeg", photo, photoTaken) to photo
            list += entry("rh_nodate.png", FOLDER, "image/png", noDate, LocalDateTime.of(2020, 1, 2, 12, 0).atZone(utc).toInstant().toEpochMilli()) to noDate
            list += entry("rh_clash.jpg", FOLDER, "image/jpeg", clash, LocalDateTime.of(2022, 1, 1, 9, 0).atZone(zone).toInstant().toEpochMilli()) to clash
            list += entry("rh_same.jpg", FOLDER, "image/jpeg", same, LocalDateTime.of(2023, 7, 7, 7, 7, 7).atZone(zone).toInstant().toEpochMilli()) to same
            list += entry("rh_refused.jpg", "Android/data/com.example.none/", "image/jpeg", refused, 0) to refused
            if (video != null) list += entry("rh_video.mp4", "Movies/RestoreHarness/", "video/mp4", video, LocalDateTime.of(2019, 3, 4, 5, 6, 7).atZone(utc).toInstant().toEpochMilli()) to video
            for ((e, b) in list) seal(c, e, b)
            saveEntries(c, list.map { it.first })
            // On the phone already: another photo of the clash's name in its folder, and the very same photo (with location tags) elsewhere.
            val clashId = libraryFile(c, "rh_clash.jpg", FOLDER, "image/jpeg", clashOld)
            val sameId = libraryFile(c, "rh_same_here.jpg", "Pictures/RestoreHarnessHere/", "image/jpeg", same)
            File(dir(c), "clash-old.sha").writeText(sha(clashOld) + " " + clashId)
            File(dir(c), "same.id").writeText(sameId.toString())
            val q = queueOf(c)
            q.delete()
            q.begin(list.map { it.first.id to it.first.size }, allowMetered = false)
            Log.i(TAG, "seed: ${list.size} entries sealed (video ${video != null}, ${video?.size ?: 0} bytes), clash row $clashId, same row $sameId, queue going")
        }

        // --------------------------------------------------------------------------------------------------------- runs

        private fun engine(c: Context, queue: RestoreQueueFile, bucket: BucketReader, window: Int = CloudChunks.PHOTO_WINDOW, syncEvery: Long = RestoreEngine.SYNC_EVERY) = RestoreEngine(
            queue = queue,
            bucket = bucket,
            phone = AndroidRestorePhone(c),
            ledger = LedgerOf(BackupStores.ledger(c), TARGET),
            entryOf = { entries(c)[it] },
            idOf = idOf(),
            running = BackupRunning(),
            onState = { s -> Log.i(TAG, "state: ${s.status} total ${s.total} restored ${s.restored} here ${s.alreadyHere} trash ${s.inTrash} failed ${s.failed} dates not kept ${s.datesNotKept} bytes ${s.bytesDone}/${s.bytesTotal}") },
            window = window,
            syncEvery = syncEvery,
            log = AppLog,
        )

        private fun run(c: Context, queue: RestoreQueueFile, bucket: BucketReader) {
            val end = engine(c, queue, bucket).run()
            Log.i(TAG, "run: ended ${end.status}, restored ${end.restored}, here ${end.alreadyHere}, failed ${end.failed}, dates not kept ${end.datesNotKept}, need ${end.needBytes}")
            logQueue(queue)
        }

        private fun logQueue(queue: RestoreQueueFile) {
            val q = queue.load() ?: run {
                Log.i(TAG, "queue: none")
                return
            }
            for (it in q.items) Log.i(TAG, "queue item ${it.id.take(8)}: ${it.step} done ${it.done}/${it.size} uri ${it.uri} why ${it.why}")
            Log.i(TAG, "queue: ${q.status}, orphans ${q.orphans.size}")
        }

        private fun big(c: Context) {
            queueOf(c, "big.json").load()?.takeIf { it.status != com.markfoundry.gallery.backup.cloud.library.RestoreStatus.DONE }?.let {
                Log.w(TAG, "big: a big queue is part way (${it.status}): resume it, it is not begun again")
                return
            }
            val e = newBig(c)
            val plain = e.size
            val q = queueOf(c, "big.json")
            q.delete()
            q.begin(listOf(e.id to e.size), allowMetered = false)
            Log.i(TAG, "big: $plain bytes, ${CloudFormat.chunkCount(plain, CloudChunks.CHUNK)} chunks, kill me part way")
            val end = engine(c, q, LocalBucket(dir(c), delayMs = 700), window = 1, syncEvery = 2L * CloudChunks.CHUNK).run()
            Log.i(TAG, "big: ended ${end.status} (not killed?)")
            logQueue(q)
        }

        /** A new file and a new id each time (an id is a file's own: one already restored is found by its ledger row). */
        private fun newBig(c: Context): CloudEntry {
            val n = (System.currentTimeMillis() / 1000 % 100_000).toInt()
            val plain = png(n, 2400, 1800, noise = true)
            val e = entry("rh_big$n.png", FOLDER, "image/png", plain, LocalDateTime.of(2020, 2, 2, 2, 2).atZone(utc).toInstant().toEpochMilli())
            seal(c, e, plain)
            saveEntries(c, entries(c).values.filter { it.id != e.id } + e)
            return e
        }

        private fun resume(c: Context) {
            val q = queueOf(c, "big.json")
            val item = q.load()?.items?.singleOrNull() ?: run {
                Log.w(TAG, "resume: no big queue")
                return
            }
            Log.i(TAG, "resume: before, step ${item.step} done ${item.done}/${item.size} status ${q.load()?.status}")
            val phone = AndroidRestorePhone(c)
            item.uri?.let { uri ->
                val look = phone.look(uri)
                Log.i(TAG, "resume: the row after the kill is ${look.javaClass.simpleName}, length ${(look as? RowState.Pending)?.length}")
                val reopened = phone.open(uri)
                Log.i(TAG, "resume: reopened rw ${reopened != null}")
                reopened?.use { f -> Log.i(TAG, "resume: its length ${f.length()}, a read of the first byte ${f.read().use { it.read() }}") }
            }
            // A kill leaves the status as it was (going): Continue is what makes it go; the harness is the tap here.
            q.continueNow()
            val end = engine(c, q, LocalBucket(dir(c)), window = 1, syncEvery = 2L * CloudChunks.CHUNK).run()
            Log.i(TAG, "resume: ended ${end.status}, restored ${end.restored}")
            logQueue(q)
            val e = entries(c).getValue(item.id)
            rows(c).filter { it.name.startsWith("rh_big") }.forEach { r ->
                Log.i(TAG, "resume: row ${r.id} ${r.name} pending ${r.pending} size ${r.size} sha ok ${sha(read(c, r.id)) == e.sha256}")
            }
        }

        // --------------------------------------------------------------------------------------------------------- what MediaStore holds

        class Row(val id: Long, val name: String, val path: String, val size: Long, val taken: Long?, val modifiedSec: Long, val addedSec: Long, val pending: Boolean, val owner: String?, val mime: String)

        fun rows(c: Context): List<Row> {
            val out = ArrayList<Row>()
            val args = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'rh\\_%' ESCAPE '\\'")
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            val cols = arrayOf(
                MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.MIME_TYPE,
            )
            c.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), cols, args, null)?.use { k ->
                while (k.moveToNext()) {
                    out += Row(k.getLong(0), k.getString(1), k.getString(2) ?: "", k.getLong(3), if (k.isNull(4)) null else k.getLong(4), k.getLong(5), k.getLong(6), k.getInt(7) == 1, k.getString(8), k.getString(9) ?: "")
                }
            }
            return out
        }

        private fun uriOfRow(id: Long): Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY, id)

        private fun read(c: Context, id: Long): ByteArray {
            val uri = MediaStore.setRequireOriginal(uriOfRow(id))
            return c.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        }

        private fun day(ms: Long?): String = ms?.let { java.time.Instant.ofEpochMilli(it).toString() } ?: "null"

        private fun report(c: Context) {
            val all = entries(c)
            val records = BackupStores.ledger(c).records(TARGET)
            val before = rows(c)
            for (r in before) logRow(c, "now", r, all, records)
            // A rescan of each shown row (MediaScannerConnection), then the same reads again: does a later scan move DATE_TAKEN or DATE_MODIFIED?
            val paths = before.filter { !it.pending }.mapNotNull { r -> dataPath(c, r.id) }
            val done = CountDownLatch(paths.size)
            MediaScannerConnection.scanFile(c, paths.toTypedArray(), null) { _, _ -> done.countDown() }
            Log.i(TAG, "report: rescan of ${paths.size} answered ${done.await(30, TimeUnit.SECONDS)}")
            for (r in rows(c)) logRow(c, "rescanned", r, all, records)
            logQueue(queueOf(c))
        }

        private fun dataPath(c: Context, id: Long): String? =
            c.contentResolver.query(uriOfRow(id), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { k -> if (k.moveToFirst()) k.getString(0) else null }

        private fun logRow(c: Context, label: String, r: Row, all: Map<String, CloudEntry>, records: Map<String, com.markfoundry.gallery.domain.BackupRecord>) {
            val e = all.values.firstOrNull { r.name.substringBefore(" (").substringBeforeLast('.') == it.name.substringBeforeLast('.') }
            val rec = records.values.firstOrNull { it.key.substringBefore('#').endsWith("/" + r.name) || it.key.substringBefore('#') == r.path + r.name }
            val bytesOk = if (r.pending) "hidden" else e?.sha256?.let { (sha(read(c, r.id)) == it).toString() } ?: "no entry"
            Log.i(
                TAG,
                "$label ${r.id} ${r.path}${r.name} mime ${r.mime} pending ${r.pending} own ${r.owner == c.packageName} size ${r.size} " +
                    "taken ${day(r.taken)} (list ${day(e?.takenMs)}, same ${r.taken == e?.takenMs}) modified ${r.modifiedSec} added ${r.addedSec} " +
                    "ledger modified ${rec?.modifiedMs} (equal ${rec?.modifiedMs == r.modifiedSec * 1000}) " +
                    "date wanted ${e?.let { day(RestoreEngine.dateOf(it)) }} (modified is it ${e?.let { RestoreEngine.dateOf(it) / 1000 == r.modifiedSec }}) bytes ok $bytesOk",
            )
        }

        // --------------------------------------------------------------------------------------------------------- item 4

        /** A bucket-like target (files by id, a ledger that is believed, as BucketBackupTarget) that keeps nothing and counts what the engine would upload. */
        private class CountingTarget : KeyedTarget {
            val uploads = ArrayList<String>()
            override val id = TARGET
            override val keepsModifiedTime = true
            override fun freeBytes(): Long? = null
            override fun list(dir: List<String>): List<TargetEntry> = emptyList()
            override fun open(dir: List<String>, entry: TargetEntry): InputStream? = null
            override fun delete(dir: List<String>, name: String) = false
            override fun alreadyHas(source: com.markfoundry.gallery.domain.BackupSource) = false
            override fun pathFor(source: com.markfoundry.gallery.domain.BackupSource) = "o/" + idFor(source.key)
            override fun startFile(source: com.markfoundry.gallery.domain.BackupSource): TargetFile = startFile(emptyList(), source.name).also { uploads += source.name }
            override fun startFile(dir: List<String>, tempName: String): TargetFile {
                val out = ByteArrayOutputStream()
                return object : TargetFile {
                    override val output: OutputStream = out
                    override fun finish(): Long = out.size().toLong()
                    override fun readBack(): InputStream = out.toByteArray().inputStream()
                    override fun commit(name: String, modifiedMs: Long) = Unit
                    override fun discard() = Unit
                }
            }
        }

        private fun item4(c: Context) {
            val items = (MediaSource.read(c) as? MediaRead.Items)?.items ?: run {
                Log.w(TAG, "item4: the library did not answer")
                return
            }
            // The real selection rule, then only the harness's own files (the emulator may hold other photos).
            val sources = AndroidRestorePhone.sourcesOf(items).filter { it.name.startsWith("rh_") }
            for (s in sources) Log.i(TAG, "item4: source ${s.key} size ${s.sizeBytes} modified ${s.modifiedMs} recorded ${BackupStores.ledger(c).records(TARGET)[s.key]?.let { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs }}")
            val target = CountingTarget()
            val result = BackupEngine(target, BackupStores.ledger(c), MediaStoreReader(c), BackupArrangement.BY_DATE).run(sources)
            Log.i(TAG, "item4: ${sources.size} sources, backup ended ${result.end}, copied ${result.copied}, already ${result.alreadyThere}, failed ${result.failed}, uploads ${target.uploads}")
        }

        // --------------------------------------------------------------------------------------------------------- views

        private fun views(c: Context) {
            val id = File(dir(c), "same.id").readText().trim().toLong()
            val e = entries(c).values.single { it.name == "rh_same.jpg" }
            val uri = uriOfRow(id)
            val plain = c.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val original = c.contentResolver.openInputStream(MediaStore.setRequireOriginal(uri))!!.use { it.readBytes() }
            val redacted = try {
                c.contentResolver.openInputStream(MediaStore.getRedactedUri(c.contentResolver, uri)!!)!!.use { it.readBytes() }
            } catch (x: Exception) {
                Log.w(TAG, "views: the redacted view does not open, ${x.javaClass.simpleName}")
                null
            }
            Log.i(TAG, "views: plain is the backed-up bytes ${sha(plain) == e.sha256}, original ${sha(original) == e.sha256}, redacted ${redacted?.let { sha(it) == e.sha256 }} (redacted differs from original ${redacted?.let { !it.contentEquals(original) }}, sizes ${plain.size}/${original.size}/${redacted?.size})")
            val port = AndroidRestorePhone(c)
            val row = port.sameSize(e.size).firstOrNull { it.mediaId == id }
            if (row != null) {
                val o = runCatching { port.hash(row, View.ORIGINAL).sha256 == e.sha256 }
                val r = runCatching { port.hash(row, View.REDACTED).sha256 == e.sha256 }
                Log.i(TAG, "views: through the port, ORIGINAL ${o.getOrNull() ?: o.exceptionOrNull()?.javaClass?.simpleName} REDACTED ${r.getOrNull() ?: r.exceptionOrNull()?.javaClass?.simpleName}")
            } else {
                Log.w(TAG, "views: the port does not list the row by its size")
            }
        }

        // --------------------------------------------------------------------------------------------------------- no room, the worker

        private fun noRoom(c: Context) {
            val free = AndroidRestorePhone(c).freeBytes()
            val e = CloudEntry(idFor("rh_huge.jpg"), "rh_huge.jpg", FOLDER, "image/jpeg", free + 1, 1_700_000_000_000, 0, 0, 0, false, "0".repeat(64), false, 1_700_000_000_000)
            saveEntries(c, entries(c).values.filter { it.id != e.id } + e)
            val q = queueOf(c, "huge.json")
            q.delete()
            q.begin(listOf(e.id to e.size), allowMetered = false)
            val bucket = LocalBucket(dir(c))
            val before = rows(c).size
            val end = engine(c, q, bucket).run()
            Log.i(TAG, "noroom: free $free, ended ${end.status}, needs ${end.needBytes} more, windows read ${bucket.windows}, rows made ${rows(c).size - before}")
        }

        private fun worker(c: Context) {
            // The real worker, scheduler and notification over the harness's bucket and list (this process only: a new process opens the real one).
            RestoreWiring.open = { _, _, _ ->
                RestoreOpen.Ready(RestoreSession(STAMP, TARGET, LocalBucket(dir(c), delayMs = 6_000), { RestoreList { entries(c)[it] } }, idOf()))
            }
            val all = listOf(newBig(c))
            RestoreScheduler.queueFile(c).delete()
            RestoreScheduler.begin(c, all.map { it.id to it.size }, allowMetered = false) { AndroidRestorePhone(c) }
            Thread.sleep(3_000)
            workerState(c)
        }

        private fun workerState(c: Context) {
            val q = RestoreQueueFile(RestoreScheduler.queueFile(c), null).load()
            val infos = androidx.work.WorkManager.getInstance(c).getWorkInfosForUniqueWork(RestoreScheduler.UNIQUE).get()
            Log.i(TAG, "worker: queue ${q?.status} steps ${q?.items?.map { "${it.step}:${it.done}" }}, work ${infos.map { "${it.state} attempt ${it.runAttemptCount}" }}")
        }

        // --------------------------------------------------------------------------------------------------------- dates, the clash

        private fun clashCheck(c: Context) {
            val (oldSha, oldId) = File(dir(c), "clash-old.sha").readText().trim().split(" ")
            val now = sha(read(c, oldId.toLong()))
            Log.i(TAG, "clashcheck: the file that had the name is unchanged ${now == oldSha}, rows named rh_clash* ${rows(c).count { it.name.startsWith("rh_clash") }}")
        }

        private fun takenOf(c: Context, id: Long): String =
            c.contentResolver.query(uriOfRow(id), arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)?.use { k ->
                if (k.moveToFirst()) "taken ${if (k.isNull(0)) "null" else day(k.getLong(0))} modified ${k.getLong(1)}" else "gone"
            } ?: "no answer"

        private fun rescan(c: Context, id: Long) {
            val path = dataPath(c, id) ?: return
            val done = CountDownLatch(1)
            MediaScannerConnection.scanFile(c, arrayOf(path), null) { _, _ -> done.countDown() }
            done.await(20, TimeUnit.SECONDS)
        }

        /** Two ways a restore could keep DATE_TAKEN, measured: a later update of the column, and the file's time set to the original's before the publish. */
        private fun dateFix(c: Context) {
            val r = c.contentResolver
            val zone = ZoneId.systemDefault()
            val taken = LocalDateTime.of(2021, 6, 15, 10, 20, 30).atZone(zone).toInstant().toEpochMilli()
            // 1. An update of DATE_TAKEN on a shown row of this app's own, then a rescan.
            val photo = rows(c).firstOrNull { it.name == "rh_photo.jpg" }
            if (photo != null) {
                val n = try {
                    r.update(uriOfRow(photo.id), ContentValues().apply { put(MediaStore.MediaColumns.DATE_TAKEN, taken) }, null, null)
                } catch (e: Exception) {
                    Log.w(TAG, "datefix: the update threw ${e.javaClass.simpleName}")
                    -1
                }
                Log.i(TAG, "datefix 1: update changed $n, now ${takenOf(c, photo.id)}")
                rescan(c, photo.id)
                Log.i(TAG, "datefix 1: after a rescan ${takenOf(c, photo.id)}")
            }
            // 2. A new hidden row whose file time is set to the original's (a minute after it was taken) before the publish.
            val bytes = jpeg(c, 8, "2021:06:15 10:20:30", gps = false)
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "rh_mtime.jpg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                put(MediaStore.MediaColumns.DATE_TAKEN, taken)
            }
            val uri = r.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)!!
            r.openFileDescriptor(uri, "rw")!!.use { fd -> java.io.FileOutputStream(fd.fileDescriptor).write(bytes) }
            val id = ContentUris.parseId(uri)
            val path = dataPath(c, id)
            val set = path?.let { File(it).setLastModified(taken + 60_000) }
            Log.i(TAG, "datefix 2: hidden row, the file's time set ${set}, file time now ${path?.let { File(it).lastModified() }}")
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            Log.i(TAG, "datefix 2: published, ${takenOf(c, id)} (taken wanted ${day(taken)}, modified wanted ${(taken + 60_000) / 1000})")
            rescan(c, id)
            Log.i(TAG, "datefix 2: after a rescan ${takenOf(c, id)}")
        }

        // --------------------------------------------------------------------------------------------------------- cleanup

        private fun cleanup(c: Context) {
            // Only this app's own rows whose names the harness made: shown, hidden and in Trash.
            val args = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'rh\\_%' ESCAPE '\\'")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(c.packageName))
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            val n = c.contentResolver.delete(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL), args)
            BackupStores.ledger(c).clear(TARGET)
            RestoreQueueFile(RestoreScheduler.queueFile(c), STAMP).load()?.let { RestoreScheduler.queueFile(c).delete() }
            dir(c).deleteRecursively()
            Log.i(TAG, "cleanup: $n rows of this app deleted, ledger rows of the harness cleared, files gone; rows left ${rows(c).size}")
        }
    }
}
