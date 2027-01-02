package com.markfoundry.gallery.cloudlib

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
import android.provider.MediaStore
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.MediaStoreReader
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.library.CloudCaches
import com.markfoundry.gallery.backup.cloud.restore.AndroidRestorePhone
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.cloud.restore.RestoreWiring
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.gallery.freeup.BucketCopies
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.cloudgrid.CloudGridSession
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryWiring
import com.markfoundry.gallery.ui.cloudlib.phoneLibraryHost
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.vault.Rng
import com.markfoundry.gallery.vault.android.KeystoreDeviceKey
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.cloud.BucketDoors
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudSecrets
import com.markfoundry.sealedbucket.backup.cloud.HarnessKit
import com.markfoundry.sealedbucket.backup.cloud.LibraryHost
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreJob
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.net.BucketConsent
import com.markfoundry.sealedbucket.net.BucketGateway
import com.markfoundry.sealedbucket.net.BucketPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.random.Random

/** The phone's sealed key file, as an older build kept it: the harnesses write one and look at it. */
internal fun secretsFileOf(app: Context) = CloudSecrets(File(app.noBackupFilesDir, CloudStores.SECRETS_FILE), KeystoreDeviceKey(CloudStores.KEY_ALIAS))

/**
 * The integration harness (cloud phase 2, docs/CLOUD_BACKUP.md 13.6): the **real** Cloud library ([com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit]
 * with the real index, thumbnails and originals) and the **real** restore (scheduler, worker, engine, phone port) over a bucket of synthetic
 * photos and a video sealed on this phone with the real format ([MemBucket], no network), reached from the real Back up page. [seed] keeps a
 * destination as setup keeps one (a host under `.invalid`, which never resolves, and a key made at run time); while its mark is there the
 * library's visit and the restore's session read [MemBucket] instead of the network. [install] runs at every start of the process (a debug
 * provider), so a restore goes on after a kill. Debug builds only.
 */
object IntegHarness {
    private const val TAG = "IntegHarness"
    const val HOST = "s3.harness.invalid"
    const val BUCKET = "integ-bucket"
    private const val REGION = "us-east-1"
    const val FOLDER = "Pictures/IntegHarness/"
    const val FOLDER_HERE = "Pictures/IntegHarnessHere/"
    const val FOLDER_FREE = "Pictures/IntegHarnessFree/"
    private const val FOLDER_PRIVATE = "Pictures/IntegHarnessPrivate/"
    private const val PER_SEGMENT = 20
    private const val DAY = 24 * 3_600_000L

    private fun dir(c: Context) = File(c.applicationContext.filesDir, "integ-harness")
    private fun bucketDir(c: Context) = File(dir(c), "bucket")
    private fun slowFile(c: Context) = File(dir(c), "slow")
    private fun downFile(c: Context) = File(dir(c), "down")
    private fun mark(c: Context) = File(dir(c), "on")

    fun on(c: Context): Boolean = mark(c).isFile

    private val targetId get() = BackupTargetIds.cloud(HOST, BUCKET, "")

    /** At every start of the process: the library's visit and the restore's session, which use the harness bucket only while its mark is there. */
    fun install() {
        CloudLibraryWiring.visit = { c -> repository(c.applicationContext).library(phoneLibraryHost(c)) }
        RestoreWiring.open = { c, scope, link -> if (on(c)) restore(c.applicationContext, link).open(scope) else RestoreWiring.openBucket(c, scope, link) }
        BucketCopies.repository = { c -> repository(c.applicationContext) }
        // The Photos grid's own session (docs/CLOUD_GRID.md): the same offline host, over the harness bucket while its mark is there.
        CloudGridSession.visitOf = { c -> repository(c.applicationContext).library(CloudGridSession.offline(phoneLibraryHost(c))) }
        CloudGridSession.previewVisitOf = { c -> repository(c.applicationContext).library(CloudGridSession.online(phoneLibraryHost(c))) }
    }

    /**
     * The phone's repository (the same saved choices, secrets, folders, reasons, consent and tries) with one difference: while the mark is there its
     * doors and the engine's network are [MemBucket], checked when each client opens its own (off the main thread); without the mark they are the app's.
     */
    private fun repository(app: Context) = CloudSession.repository(
        { CloudStores.config(app).flow.value }, app.noBackupFilesDir, app.cacheDir, KeystoreDeviceKey(CloudStores.KEY_ALIAS),
        doors = { consent -> doors(app, consent) },
        transports = { if (on(app)) MemBucket(bucketDir(app), BUCKET, slowFile(app), downFile(app)) else CloudSession.transports() },
    )

    private fun doors(app: Context, consent: BucketConsent): BucketDoors {
        val phone = CloudSession.doors(consent)
        return BucketDoors { to, access ->
            if (!on(app)) {
                phone.open(to, access)
            } else {
                BucketPolicy.forDestination(to.host, to.bucket)?.let { BucketGateway(it, MemBucket(bucketDir(app), to.bucket, slowFile(app), downFile(app)), consent, access, to.region) }
            }
        }
    }

    /** `RestoreWiring.job` over [repository]. */
    private fun restore(app: Context, link: () -> Link): RestoreJob =
        repository(app).restore(LibraryHost(link, { AndroidRestorePhone(app) }, RestoreWiring.ledger(app), { source -> MediaStoreReader.uriOf(source).toString() }))

    // ------------------------------------------------------------------------------------------------------------- seed

    /**
     * A new bucket and destination: [photos] photos over months, a large photo (slow to restore), a video, a photo that is already on this phone
     * (a library file made here, filed under the id a backup would give it), one whose original is missing, one whose original is damaged, and one
     * from a folder the backup recorded as blurred, with a private video and a normal photo beside them. Then the destination as setup keeps it,
     * allowed, and the mark.
     */
    fun seed(c: Context, photos: Int, freeUp: Boolean = false): List<CloudEntry> {
        clean(c)
        val app = c.applicationContext
        val code: CloudCode = HarnessKit.newCode()
        val master = HarnessKit.newMaster()
        val idOf = HarnessKit.idsOf(master)
        val root = bucketDir(app).also { it.mkdirs() }
        fun put(key: String, bytes: ByteArray) = File(root, key).also { it.parentFile?.mkdirs() }.writeBytes(bytes)
        put("repo.json", HarnessKit.repoJson(code))
        put("k", HarnessKit.wrapMaster(code, master))

        val base = 1_748_779_200_000L // 1 June 2025, 12:00 UTC
        val entries = ArrayList<CloudEntry>()
        fun add(name: String, folder: String, mime: String, plain: ByteArray?, thumb: ByteArray?, taken: Long, w: Int, h: Int, isPrivate: Boolean = false, sourceKey: String = folder + name, size: Long = plain?.size?.toLong() ?: 0, modified: Long = taken) {
            val id = idOf(sourceKey, size, modified)
            val e = CloudEntry(id, name, folder, mime, size, modified, taken, w, h, isPrivate, plain?.let(::sha), thumb != null, taken + DAY)
            if (plain != null) sealOriginal(File(root, "o/$id").also { it.parentFile?.mkdirs() }, master, e, plain)
            if (thumb != null) put("t/$id", HarnessKit.seal(master, CloudFormat.KIND_THUMB, HarnessKit.fromHex(id)!!, thumb))
            entries += e
        }
        for (i in 1..photos) {
            val bytes = jpeg(1200, 900, i)
            add("IH_%03d.jpg".format(i), FOLDER, "image/jpeg", bytes, jpeg(320, 240, i, 80), base - i * 3 * DAY, 1200, 900)
        }
        add("IH_large.png", FOLDER, "image/png", png(1800, 1400, 7), jpeg(320, 240, 7, 80), base + DAY, 1800, 1400)
        mp4(app, 150)?.let { add("IH_video.mp4", FOLDER, "video/mp4", it, jpeg(320, 240, 50, 80), base + 2 * DAY, 320, 240) } ?: Log.w(TAG, "seed: no video encoder")
        // Already on this phone: a library file made now, under the id a backup would file it by now (tier B of LocalMatch).
        val hereBytes = jpeg(1200, 900, 99)
        if (libraryFile(app, "IH_here.jpg", FOLDER_HERE, hereBytes)) {
            val source = AndroidRestorePhone(app).library().firstOrNull { it.relativePath == FOLDER_HERE && it.name == "IH_here.jpg" }
            if (source != null) {
                add("IH_here.jpg", FOLDER_HERE, "image/jpeg", hereBytes, jpeg(320, 240, 99, 80), base + 3 * DAY, 1200, 900, sourceKey = source.key, size = source.sizeBytes, modified = source.modifiedMs)
            } else {
                Log.w(TAG, "seed: the library file is not in the phone's library")
            }
        }
        // Its original is not in the bucket any more; and one whose last chunk does not pass its check.
        val missing = jpeg(1200, 900, 77)
        add("IH_missing.jpg", FOLDER, "image/jpeg", missing, jpeg(320, 240, 77, 80), base + 4 * DAY, 1200, 900)
        File(root, "o/${entries.last().id}").delete()
        add("IH_damaged.jpg", FOLDER, "image/jpeg", jpeg(1200, 900, 66), jpeg(320, 240, 66, 80), base + 5 * DAY, 1200, 900)
        RandomAccessFile(File(root, "o/${entries.last().id}"), "rw").use { f ->
            f.seek(f.length() - 40)
            val b = f.read()
            f.seek(f.length() - 40)
            f.write(b xor 1)
        }
        add("IH_private.jpg", FOLDER_PRIVATE, "image/jpeg", jpeg(1200, 900, 55), jpeg(320, 240, 55, 80), base + 6 * DAY, 1200, 900, isPrivate = true)
        // Beside the private photo in the grid's order, so the viewer swipes from a normal photo onto a private photo and a private video.
        add("IH_beside.jpg", FOLDER, "image/jpeg", jpeg(1200, 900, 44), jpeg(320, 240, 44, 80), base + 7 * DAY, 1200, 900)
        mp4(app, 120)?.let { add("IH_private.mp4", FOLDER_PRIVATE, "video/mp4", it, jpeg(320, 240, 33, 80), base + 8 * DAY, 320, 240, isPrivate = true) }

        // Free up space for the bucket (sealed-bucket/spec/CLOUD_DELETE.md 11): photos on this phone, each in the bucket with its ledger row as a backup leaves them.
        // IHF_01 to IHF_06 have a whole copy; IHF_07's copy is of other bytes; IHF_08's entry has no checksum; IHF_09's object is not there; IHF_10 has no
        // row (not backed up yet); IHF_11's row is of another size (changed since it was backed up). The harness folder is a backed-up folder.
        if (freeUp) {
            val bytes = (1..11).associate { n -> "IHF_%02d.jpg".format(n) to jpeg(1200, 900, 200 + n) }
            for ((name, b) in bytes) libraryFile(app, name, FOLDER_FREE, b)
            val rows = ArrayList<BackupRecord>()
            val now = System.currentTimeMillis()
            for (s in AndroidRestorePhone(app).library().filter { it.relativePath == FOLDER_FREE }.sortedBy { it.name }) {
                val n = s.name.removePrefix("IHF_").removeSuffix(".jpg").toIntOrNull() ?: continue
                if (n == 10) continue
                val plain = if (n == 7) bytes.getValue(s.name).copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } else bytes.getValue(s.name)
                add(s.name, FOLDER_FREE, "image/jpeg", plain, jpeg(320, 240, 200 + n, 80), s.dateMs.takeIf { it > 0 } ?: s.modifiedMs, 1200, 900, sourceKey = s.key, size = s.sizeBytes, modified = s.modifiedMs)
                val e = entries.last()
                if (n == 8) entries[entries.size - 1] = e.copy(sha256 = null)
                if (n == 9) File(root, "o/${e.id}").delete()
                rows += BackupRecord(s.key, if (n == 11) s.sizeBytes + 1 else s.sizeBytes, s.modifiedMs, "o/${e.id}", now)
            }
            val ledger = BackupStores.ledger(app)
            for (r in rows) ledger.record(targetId, r)
            BackupStores.config(app).update { it.copy(albums = it.albums + FOLDER_FREE) }
            Log.i(TAG, "seed: free up, ${rows.size} ledger rows")
        }

        for ((i, part) in entries.chunked(PER_SEGMENT).withIndex()) {
            val seq = i + 1
            val name = "%032x".format(seq)
            put("x/$name", HarnessKit.seal(master, CloudFormat.KIND_INDEX, HarnessKit.segmentId(name)!!, CloudEntry.segment(seq, part)))
        }

        // The destination, as setup keeps it: the secrets (a key made now, never a real one), the choices with the consent given.
        secretsFileOf(app).save(hex(Rng.bytes(12)), hex(Rng.bytes(20)), code, master, targetId)
        CloudStores.keepNewDestination(app, CloudConfig(provider = CloudProvider.CUSTOM, host = HOST, region = REGION, bucket = BUCKET).withConsent(true))
        master.fill(0)
        code.wipe()
        mark(app).createNewFile()
        Log.i(TAG, "seed: ${entries.size} entries in ${(entries.size + PER_SEGMENT - 1) / PER_SEGMENT} segments, ${root.walkTopDown().count { it.isFile }} objects")
        return entries
    }

    /** Marks [folder] blurred on this phone ([on]) or not, as Album options would: the cloud viewer covers what it backed up from there. */
    fun blur(c: Context, folder: String, on: Boolean) {
        PrivateBlur.init(c.applicationContext)
        PrivateBlur.global.setBlurred(folder, on)
        Log.i(TAG, "blur: ${if (on) "on" else "off"}")
    }

    /** [ms] before each read of an original (0: none). */
    fun slow(c: Context, ms: Long) {
        dir(c).mkdirs()
        if (ms > 0) slowFile(c).writeText(ms.toString()) else slowFile(c).delete()
        Log.i(TAG, "slow: $ms ms a read of an original")
    }

    /** The bucket down ([on]): every request fails as an unreachable bucket does, so what opens came from the phone's saved copies. */
    fun down(c: Context, on: Boolean) {
        dir(c).mkdirs()
        if (on) downFile(c).writeText("down") else downFile(c).delete()
        Log.i(TAG, "down: $on")
    }

    /** What is on the phone now, counts only: the destination, the saved copies, the queue, the restored files. */
    fun report(c: Context) {
        val app = c.applicationContext
        fun size(f: File) = if (f.exists()) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else -1L
        val queue = RestoreScheduler.queueFile(app)
        RestoreScheduler.refresh(app)
        Log.i(TAG, "report: mark ${on(app)}, cloud ${BackupStores.config(app).flow.value.isCloud}, key ${secretsFileOf(app).exists()}, served ${MemBucket.served.get()}")
        Log.i(TAG, "report: saved list ${size(File(app.noBackupFilesDir, CloudStores.LIBRARY_DIR))} B, thumbs ${size(File(app.cacheDir, "cloud-thumbs"))} B, media ${size(File(app.cacheDir, "cloud-media"))} B (${CloudCaches.savedCopies(app).items} items), open ${size(File(app.cacheDir, "cloud-open"))} B, queue ${if (queue.isFile) queue.length() else -1} B")
        Log.i(TAG, "report: restore ${RestoreScheduler.state.value.status}, ${RestoreScheduler.state.value.restored} of ${RestoreScheduler.state.value.total}")
        for ((folder, rows) in rows(app).groupBy { it.first }) Log.i(TAG, "report: $folder ${rows.count { !it.second }} shown, ${rows.count { it.second }} hidden")
    }

    /** The app's own rows under the harness folders (and Pictures/Restored): folder and whether hidden. */
    private fun rows(c: Context): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        val q = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "(${MediaStore.MediaColumns.RELATIVE_PATH} LIKE 'Pictures/IntegHarness%' OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE 'Pictures/Restored/%') AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(c.packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        c.contentResolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING), q, null)?.use { cur ->
            while (cur.moveToNext()) out += cur.getString(0).orEmpty() to (cur.getInt(1) == 1)
        }
        return out
    }

    /** Everything the harness made: the app's rows under its folders (and Pictures/Restored), the bucket, the mark; and its destination, forgotten. */
    fun clean(c: Context) {
        val app = c.applicationContext
        val config = BackupStores.config(app)
        if (config.flow.value.cloudTarget == targetId) {
            CloudStores.forget(app, targetId)
            CloudStores.config(app).update { CloudConfig() }
            config.update { it.withoutDestination() }
        }
        // What the Free up space seed left: its ledger rows and its folder among the backed-up ones.
        BackupStores.ledger(app).clear(targetId)
        if (FOLDER_FREE in config.flow.value.albums) config.update { it.copy(albums = it.albums - FOLDER_FREE) }
        val q = android.os.Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "(${MediaStore.MediaColumns.RELATIVE_PATH} LIKE 'Pictures/IntegHarness%' OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE 'Pictures/Restored/%') AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(app.packageName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val deleted = app.contentResolver.delete(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), q)
        dir(app).deleteRecursively()
        PrivateBlur.init(app)
        if (PrivateBlur.global.current.isMarked(FOLDER)) PrivateBlur.global.setBlurred(FOLDER, false)
        Log.i(TAG, "clean: $deleted rows of the harness deleted, bucket and mark removed")
    }

    // ------------------------------------------------------------------------------------------------------------- files

    private fun sha(b: ByteArray): String = HarnessKit.hex(MessageDigest.getInstance("SHA-256").digest(b))

    private fun hex(b: ByteArray) = HarnessKit.hex(b)

    private fun sealOriginal(to: File, master: ByteArray, e: CloudEntry, plain: ByteArray) {
        to.outputStream().buffered().use { out -> HarnessKit.sealOriginal(out, master, e, plain) }
    }

    private fun picture(w: Int, h: Int, seed: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val r = Random(seed)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(r.nextInt(40, 220), r.nextInt(40, 220), r.nextInt(40, 220)))
        val paint = Paint().apply { color = Color.WHITE }
        canvas.drawCircle(w * (0.3f + 0.4f * r.nextFloat()), h / 2f, h / 4f, paint)
        paint.color = Color.BLACK
        paint.textSize = h / 6f
        canvas.drawText(seed.toString(), w / 10f, h * 0.9f, paint)
        return bmp
    }

    private fun jpeg(w: Int, h: Int, seed: Int, quality: Int = 90): ByteArray =
        ByteArrayOutputStream().also { picture(w, h, seed).compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    /** A photo of noise: large, so its restore takes several windows. */
    private fun png(w: Int, h: Int, seed: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val r = Random(seed)
        val row = IntArray(w)
        for (y in 0 until h) {
            for (x in 0 until w) row[x] = Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
            bmp.setPixels(row, 0, w, 0, y, w, 1)
        }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** A shown library file of the app's own (the harness's write, not the restore's). */
    private fun libraryFile(c: Context, name: String, folder: String, bytes: ByteArray): Boolean = try {
        val r = c.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = r.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)!!
        r.openOutputStream(uri, "w")!!.use { it.write(bytes) }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        ContentUris.parseId(uri) > 0
    } catch (e: Exception) {
        Log.w(TAG, "libraryFile: not made, ${e.javaClass.simpleName}")
        false
    }

    /** An H.264 MP4 of [frames] frames at 15 a second, made on the phone; null without an encoder. */
    private fun mp4(c: Context, frames: Int): ByteArray? = try {
        val f = File(c.cacheDir, "ih_tmp.mp4")
        val w = 320
        val h = 240
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 600_000)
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
        val until = System.currentTimeMillis() + 60_000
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
}
