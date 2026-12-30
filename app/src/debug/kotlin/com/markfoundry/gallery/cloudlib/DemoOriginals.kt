package com.markfoundry.gallery.cloudlib

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSource
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkSourceException
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.OpenResult
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.OriginalOpener
import com.markfoundry.sealedbucket.backup.cloud.library.VideoHandle
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay

/**
 * Debug builds only: the demo's originals. A photo "opens" with a progress that moves, then a picture made on the phone; a video plays a short clip
 * made on the phone (once, into the cache) through a [ChunkSource] that reads a file with a delay. [scenario] says what happens:
 * `ok` (default), `slow` (the photo's progress crawls and the video loads slowly, so "Loading this part" shows), `metered` (asks for mobile data for
 * this file), `damaged` (a photo does not pass its check; a video plays 60% and then fails), `missing`, `noroom`, `offline` (fails the first time
 * per file, then works: Try again), `bad`, `unreachable`, `refused`, `refused-noconn`.
 */
class DemoOriginals(private val context: Context, private val rows: LibraryRows, private val scenario: String) : OriginalOpener {
    private val tries = HashMap<String, Int>()
    private val sessions = AtomicInteger()

    private fun failure(id: String, allowMetered: Boolean): ChunkSourceException? = when (scenario) {
        "metered" -> if (allowMetered) null else ChunkSourceException(OpenWhy.NEEDS_METERED)
        "missing" -> ChunkSourceException(OpenWhy.MISSING)
        "noroom" -> ChunkSourceException(OpenWhy.NO_ROOM, needBytes = 12_000_000)
        "offline" -> synchronized(tries) { (tries[id] ?: 0).also { tries[id] = it + 1 } }.let { if (it == 0) ChunkSourceException(OpenWhy.OFFLINE) else null }
        "bad" -> ChunkSourceException(OpenWhy.BAD_ANSWERS)
        "unreachable" -> ChunkSourceException(OpenWhy.UNREACHABLE)
        "refused" -> ChunkSourceException(OpenWhy.REFUSED, CloudWhy.WRONG_KEY)
        "refused-noconn" -> ChunkSourceException(OpenWhy.REFUSED, CloudWhy.NO_CONNECTION)
        else -> null
    }

    override suspend fun photo(id: String, allowMetered: Boolean, progress: (Long, Long) -> Unit): OpenResult {
        val i = DemoRows.indexOf(id)
        if (i < 0) return OpenResult.Failed(OpenWhy.MISSING)
        delay(250)
        if (scenario == "damaged") return OpenResult.Failed(OpenWhy.DAMAGED)
        failure(id, allowMetered)?.let { return OpenResult.Failed(it.why, it.refused, it.needBytes) }
        val total = rows.sizeBytes(i)
        val steps = 20
        val pause = if (scenario == "slow") 700L else 120L
        progress(0, total)
        for (s in 1..steps) {
            delay(pause)
            progress(total * s / steps, total)
        }
        return OpenResult.InMemory(DemoThumbs.jpeg(i, rows.width(i).coerceAtLeast(1), rows.height(i).coerceAtLeast(1), longEdge = 1600, label = "PHOTO ${i + 1}"))
    }

    override fun video(id: String, allowMetered: Boolean): VideoHandle {
        val source = DemoChunkSource(context, scenario, failure(id, allowMetered))
        return object : VideoHandle {
            override val uri: String = "cloudvid://demo-${sessions.incrementAndGet()}"
            override val source: ChunkSource = source

            override fun close() = source.close()
        }
    }
}

/** A [ChunkSource] over the demo clip: slow when asked to be, failing at [openFailure] or (a damaged video) after 60% of the file. */
internal class DemoChunkSource(private val context: Context, private val scenario: String, private val openFailure: ChunkSourceException?) : ChunkSource, AutoCloseable {
    private var file: RandomAccessFile? = null

    @Synchronized
    override fun open(): Long {
        openFailure?.let { throw it }
        val f = file ?: RandomAccessFile(DemoVideoFile.file(context), "r").also { file = it }
        return f.length()
    }

    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        val f = file ?: throw java.io.IOException("not open")
        val slow = scenario == "slow"
        if (slow) Thread.sleep(110)
        if (scenario == "damaged" && position >= f.length() * 6 / 10) throw ChunkSourceException(OpenWhy.DAMAGED)
        f.seek(position)
        return f.read(buffer, offset, if (slow) minOf(length, 2_048) else length)
    }

    @Synchronized
    override fun close() {
        file?.close()
        file = null
    }
}

/** The demo clip: 24 s of 320 x 240 H.264 with a key frame every second, a counter of the seconds and a ball that moves, so a seek is plain to see. */
internal object DemoVideoFile {
    private const val W = 320
    private const val H = 240
    private const val FPS = 15
    private const val SECONDS = 24

    @Synchronized
    fun file(context: Context): File {
        val done = File(context.cacheDir, "demo-cloud-video.mp4")
        if (done.length() > 0) return done
        val tmp = File(context.cacheDir, "demo-cloud-video.part")
        make(tmp)
        tmp.renameTo(done)
        return done
    }

    private fun make(out: File) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 300_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(W * H)
        val info = MediaCodec.BufferInfo()
        val total = FPS * SECONDS
        var track = -1
        var frame = 0
        var inputDone = false
        var outputDone = false
        while (!outputDone) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    if (frame == total) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        draw(canvas, frame)
                        bitmap.getPixels(pixels, 0, W, 0, 0, W, H)
                        fill(codec.getInputImage(i)!!, pixels)
                        codec.queueInputBuffer(i, 0, W * H * 3 / 2, frame * 1_000_000L / FPS, 0)
                        frame++
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            when {
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                o >= 0 -> {
                    val data = codec.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        muxer.writeSampleData(track, data, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        }
        codec.stop()
        codec.release()
        muxer.stop()
        muxer.release()
        bitmap.recycle()
    }

    private fun draw(canvas: Canvas, frame: Int) {
        val second = frame / FPS
        canvas.drawColor(Color.HSVToColor(floatArrayOf((second * 15f) % 360f, 0.6f, 0.55f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        paint.textSize = 96f
        paint.isFakeBoldText = true
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("%02d".format(second), W / 2f, H / 2f + 30f, paint)
        paint.color = Color.argb(230, 255, 210, 60)
        val t = frame.toFloat() / (FPS * SECONDS)
        canvas.drawCircle(20f + (W - 40f) * t, H - 30f, 12f, paint)
    }

    private fun fill(image: android.media.Image, pixels: IntArray) {
        val (y, u, v) = image.planes.let { Triple(it[0], it[1], it[2]) }
        for (j in 0 until H) {
            for (i in 0 until W) {
                val c = pixels[j * W + i]
                val r = c shr 16 and 0xff
                val g = c shr 8 and 0xff
                val b = c and 0xff
                y.buffer.put(j * y.rowStride + i * y.pixelStride, (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte())
            }
        }
        for (j in 0 until H / 2) {
            for (i in 0 until W / 2) {
                val c = pixels[2 * j * W + 2 * i]
                val r = c shr 16 and 0xff
                val g = c shr 8 and 0xff
                val b = c and 0xff
                u.buffer.put(j * u.rowStride + i * u.pixelStride, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                v.buffer.put(j * v.rowStride + i * v.pixelStride, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
            }
        }
    }
}
