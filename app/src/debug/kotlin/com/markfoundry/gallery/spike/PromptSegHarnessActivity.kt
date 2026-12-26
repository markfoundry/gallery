package com.markfoundry.gallery.spike

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.os.Bundle
import android.os.Debug
import android.view.WindowManager
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ml.cutout.BitmapPixelSource
import com.markfoundry.gallery.ml.cutout.CutoutEngine
import com.markfoundry.gallery.ml.cutout.CutoutModelFile
import com.markfoundry.gallery.ml.cutout.CutoutSizing
import com.markfoundry.gallery.ml.cutout.MatteModel
import com.markfoundry.gallery.perf.OrtTuning
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * THROWAWAY spike (branch spike/promptseg, never merged): runs EdgeTAM int8, SlimSAM quantized and u2netp on one folder of
 * pictures and writes masks, overlays and timings. Debug builds only; reads the model files and the pictures by path, uses no network.
 *
 * `adb shell am start -n <id>/com.markfoundry.gallery.spike.PromptSegHarnessActivity --es mode edgetam|slimsam|u2netp|describe
 *   [--es models /data/local/tmp/spike] [--es photos <dir>] [--es out <dir>] [--ei hold 8]`
 * One model per launch (a cold start is then a cold start). Output goes to the app's external files dir (removed with the app).
 * The picture folder may hold `<stem>.points` next to `<stem>.jpg`: one press per line, `fx fy tag` (fractions 0..1). No file: one press in the centre.
 * Log lines name pictures by index only; the index to name map is in images.tsv.
 */
class PromptSegHarnessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val mode = intent.getStringExtra("mode") ?: "describe"
        val root = File(intent.getStringExtra("models") ?: DEFAULT_ROOT)
        val photos = File(intent.getStringExtra("photos") ?: File(root, "photos").path)
        val out = File(intent.getStringExtra("out") ?: File(getExternalFilesDir(null), "spike-out/$mode").path)
        val hold = intent.getIntExtra("hold", 8)
        thread(name = "promptseg") {
            val run = Run(root, photos, out, hold)
            try {
                when (mode) {
                    "describe" -> run.describeAll()
                    "edgetam" -> run.prompt(over(EDGETAM))
                    "slimsam" -> run.prompt(over(SLIMSAM))
                    "u2netp" -> run.u2netp()
                    else -> Log.w(TAG, "unknown mode")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "FAILED mode=$mode: ${run.clean(t.toString())} ${Log.describe(t)}")
            }
            Log.i(TAG, "END mode=$mode")
            runOnUiThread { finish() }
        }
    }

    private class Spec(val name: String, val dir: String, val encoder: String, val decoder: String, val padToSquare: Boolean)

    /** `--es dir`, `--es encoder`, `--es decoder` replace the default sub folder and file names (another export of the same model, e.g. fp32). */
    private fun over(spec: Spec) = Spec(
        spec.name,
        intent.getStringExtra("dir") ?: spec.dir,
        intent.getStringExtra("encoder") ?: spec.encoder,
        intent.getStringExtra("decoder") ?: spec.decoder,
        spec.padToSquare,
    )

    /** Where the numbers come from: one instance per launch. */
    private class Run(val root: File, val photos: File, val out: File, val holdSeconds: Int) {
        private val verbose get() = describing
        private var describing = false
        private lateinit var env: OrtEnvironment
        private val t0 = System.nanoTime()

        fun clean(s: String): String = s.replace(root.path, "<models>").replace(photos.path, "<photos>").replace(out.path, "<out>")

        private fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000.0
        private fun f1(v: Double) = "%.1f".format(v)
        private fun median(v: List<Double>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

        // ---- memory --------------------------------------------------------------------------------------------------
        private fun status(key: String): Long = File("/proc/self/status").readLines().firstOrNull { it.startsWith("$key:") }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull() ?: -1

        private fun mem(label: String) {
            Log.i(TAG, "MEM $label: pssKb=${Debug.getPss()} nativeHeapKb=${Debug.getNativeHeapAllocatedSize() / 1024} rssKb=${status("VmRSS")} peakRssKb=${status("VmHWM")}")
        }

        private fun hold(label: String) {
            mem(label)
            Log.i(TAG, "HOLD $label for $holdSeconds s")
            Thread.sleep(holdSeconds * 1000L)
            mem("$label after hold")
        }

        // ---- sessions ------------------------------------------------------------------------------------------------
        private fun startEnv() {
            val t = System.nanoTime()
            env = OrtEnvironment.getEnvironment(if (describing) OrtLoggingLevel.ORT_LOGGING_LEVEL_VERBOSE else OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING, "promptseg")
            Log.i(TAG, "env: ort=${env.version} providers=${OrtEnvironment.getAvailableProviders()} init=${f1(ms(t))} ms")
        }

        private fun open(file: File): OrtSession {
            require(file.isFile) { "model file missing" }
            return OrtSession.SessionOptions().use { o ->
                OrtTuning.configure(o, OrtTuning.FOREGROUND_THREADS)
                o.setSessionLogLevel(if (verbose) OrtLoggingLevel.ORT_LOGGING_LEVEL_VERBOSE else OrtLoggingLevel.ORT_LOGGING_LEVEL_WARNING)
                if (verbose) o.setSessionLogVerbosityLevel(0)
                env.createSession(file.path, o)
            }
        }

        private fun shape(info: NodeInfo): String = (info.info as? TensorInfo)?.let { "${it.type} ${it.shape.contentToString()}" } ?: info.info.toString()

        private fun describe(label: String, s: OrtSession) {
            for ((name, info) in s.inputInfo) Log.i(TAG, "IO $label in  $name ${shape(info)}")
            for ((name, info) in s.outputInfo) Log.i(TAG, "IO $label out $name ${shape(info)}")
        }

        fun describeAll() {
            describing = true
            startEnv()
            for (spec in listOf(EDGETAM, SLIMSAM)) {
                for ((label, file) in listOf("${spec.name}.encoder" to spec.encoder, "${spec.name}.decoder" to spec.decoder)) {
                    val t = System.nanoTime()
                    try {
                        open(File(File(root, spec.dir), file)).use { s ->
                            Log.i(TAG, "OPEN $label ok in ${f1(ms(t))} ms")
                            describe(label, s)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "OPEN $label FAILED: ${clean(e.toString())}")
                    }
                }
            }
            try {
                open(File(root, U2NETP)).use { s ->
                    Log.i(TAG, "OPEN u2netp ok")
                    describe("u2netp", s)
                }
            } catch (e: Exception) {
                Log.e(TAG, "OPEN u2netp FAILED: ${clean(e.toString())}")
            }
        }

        // ---- pictures ------------------------------------------------------------------------------------------------
        private class Press(val fx: Float, val fy: Float, val tag: String)

        private class Pic(val index: Int, val file: File, val presses: List<Press>)

        private fun pictures(): List<Pic> {
            val files = photos.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }.orEmpty().sortedBy { it.name }
            return files.mapIndexed { i, file ->
                val sidecar = File(file.parentFile, file.nameWithoutExtension + ".points")
                val presses = if (sidecar.isFile) {
                    sidecar.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { line ->
                        val p = line.split(Regex("\\s+"))
                        Press(p[0].toFloat(), p[1].toFloat(), p.getOrElse(2) { "p" })
                    }
                } else listOf(Press(0.5f, 0.5f, "center"))
                Pic(i, file, presses)
            }
        }

        private fun decode(file: File): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val target = CutoutSizing.fitLongSide(info.size.width, info.size.height, CutoutSizing.PREVIEW_MAX_SIDE)
            if (target.width != info.size.width || target.height != info.size.height) d.setTargetSize(target.width, target.height)
        }

        // ---- the prompt models -----------------------------------------------------------------------------------------
        /** How the 1024 square relates to the picture: [sx], [sy] scale picture pixels to the square, [validW] x [validH] is the part the picture covers. */
        private class Prep(val input: FloatBuffer, val sx: Float, val sy: Float, val validW: Int, val validH: Int)

        private fun prepare(bmp: Bitmap, pad: Boolean): Prep {
            val w = bmp.width
            val h = bmp.height
            val nw: Int
            val nh: Int
            if (pad) {
                val s = SIDE.toFloat() / max(w, h)
                nw = (w * s + 0.5f).toInt().coerceIn(1, SIDE)
                nh = (h * s + 0.5f).toInt().coerceIn(1, SIDE)
            } else {
                nw = SIDE
                nh = SIDE
            }
            val scaled = if (nw == w && nh == h) bmp else Bitmap.createScaledBitmap(bmp, nw, nh, true)
            val px = IntArray(nw * nh)
            scaled.getPixels(px, 0, nw, 0, 0, nw, nh)
            if (scaled !== bmp) scaled.recycle()
            val plane = SIDE * SIDE
            val buf = OrtTuning.directFloats(3 * plane) // zero-filled: the pad region is 0 in normalised space, as the reference processor pads after normalising
            for (y in 0 until nh) {
                val row = y * nw
                for (x in 0 until nw) {
                    val p = px[row + x]
                    val i = y * SIDE + x
                    buf.put(i, (((p shr 16) and 0xFF) / 255f - MEAN[0]) / STD[0])
                    buf.put(plane + i, (((p shr 8) and 0xFF) / 255f - MEAN[1]) / STD[1])
                    buf.put(2 * plane + i, ((p and 0xFF) / 255f - MEAN[2]) / STD[2])
                }
            }
            return Prep(buf, nw.toFloat() / w, nh.toFloat() / h, nw, nh)
        }

        private fun encode(enc: OrtSession, prep: Prep): OrtSession.Result =
            OnnxTensor.createTensor(env, prep.input, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong())).use { t ->
                enc.run(mapOf(enc.inputNames.first() to t))
            }

        private class Decoded(val iou: FloatArray, val obj: Float, val masks: FloatArray, val count: Int, val mh: Int, val mw: Int)

        private fun floats(v: OnnxValue): FloatArray {
            val b = (v as OnnxTensor).floatBuffer
            return FloatArray(b.remaining()).also { b.get(it) }
        }

        private var needsBoxes = false

        private fun segment(dec: OrtSession, embeddings: Map<String, OnnxValue>, x1024: Float, y1024: Float): Decoded {
            try {
                return segmentOnce(dec, embeddings, x1024, y1024)
            } catch (e: ai.onnxruntime.OrtException) {
                // The graph lists input_boxes as an input: feed it empty (no box) once and remember.
                if (needsBoxes || e.message?.contains("input_boxes") != true) throw e
                needsBoxes = true
                Log.i(TAG, "decoder asks for input_boxes: feeding an empty tensor from now on")
                return segmentOnce(dec, embeddings, x1024, y1024)
            }
        }

        private fun segmentOnce(dec: OrtSession, embeddings: Map<String, OnnxValue>, x1024: Float, y1024: Float): Decoded {
            val owned = ArrayList<OnnxTensor>()
            try {
                val feeds = HashMap<String, OnnxTensor>()
                for ((name, info) in dec.inputInfo) {
                    val ti = info.info as TensorInfo
                    val embedding = embeddings[name] as? OnnxTensor
                    when {
                        embedding != null -> feeds[name] = embedding
                        name == "input_points" -> {
                            val dims = LongArray(ti.shape.size) { 1 }.also { it[it.size - 1] = 2 }
                            feeds[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(x1024, y1024)), dims).also { owned += it }
                        }
                        name == "input_labels" -> {
                            val dims = LongArray(ti.shape.size) { 1 }
                            feeds[name] = (if (ti.type == OnnxJavaType.INT64) OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(1)), dims)
                            else OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(1f)), dims)).also { owned += it }
                        }
                        name == "input_boxes" -> if (needsBoxes) {
                            val dims = LongArray(ti.shape.size) { 1 }.also { it[it.size - 1] = 4; it[it.size - 2] = 0 }
                            feeds[name] = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), dims).also { owned += it }
                        }
                        else -> error("decoder input not fed: $name")
                    }
                }
                dec.run(feeds).use { r ->
                    var iou = FloatArray(0)
                    var obj = Float.NaN
                    var masks = FloatArray(0)
                    var count = 0
                    var mh = 0
                    var mw = 0
                    for ((name, v) in r) {
                        when {
                            name.contains("iou") -> iou = floats(v)
                            name.contains("object") -> obj = floats(v)[0]
                            name.contains("masks") -> {
                                masks = floats(v)
                                val s = (v as OnnxTensor).info.shape
                                count = s[s.size - 3].toInt()
                                mh = s[s.size - 2].toInt()
                                mw = s[s.size - 1].toInt()
                            }
                        }
                    }
                    return Decoded(iou, obj, masks, count, mh, mw)
                }
            } finally {
                owned.forEach { it.close() }
            }
        }

        /** Candidate [k] as 0/1 per picture pixel: the logits sampled bilinearly (square -> picture), threshold 0. Returns the mask and its pixel count. */
        private fun raster(d: Decoded, k: Int, prep: Prep, w: Int, h: Int, outMask: ByteArray): Int {
            val base = k * d.mh * d.mw
            val mx = IntArray(w)
            val mx1 = IntArray(w)
            val fx = FloatArray(w)
            val ratioX = d.mw.toFloat() / SIDE
            val ratioY = d.mh.toFloat() / SIDE
            for (x in 0 until w) {
                val c = ((x + 0.5f) * prep.sx) * ratioX - 0.5f
                val c0 = Math.floor(c.toDouble()).toInt()
                fx[x] = c - c0
                mx[x] = c0.coerceIn(0, d.mw - 1)
                mx1[x] = (c0 + 1).coerceIn(0, d.mw - 1)
            }
            var count = 0
            for (y in 0 until h) {
                val c = ((y + 0.5f) * prep.sy) * ratioY - 0.5f
                val c0 = Math.floor(c.toDouble()).toInt()
                val fy = c - c0
                val r0 = base + c0.coerceIn(0, d.mh - 1) * d.mw
                val r1 = base + (c0 + 1).coerceIn(0, d.mh - 1) * d.mw
                for (x in 0 until w) {
                    val top = d.masks[r0 + mx[x]] * (1 - fx[x]) + d.masks[r0 + mx1[x]] * fx[x]
                    val bottom = d.masks[r1 + mx[x]] * (1 - fx[x]) + d.masks[r1 + mx1[x]] * fx[x]
                    val on = top * (1 - fy) + bottom * fy > 0f
                    outMask[y * w + x] = if (on) 1 else 0
                    if (on) count++
                }
            }
            return count
        }

        /** Share of the valid 256 grid that is above 0 for candidate [k] (cheap, no picture-size work). */
        private fun gridArea(d: Decoded, k: Int, prep: Prep): Float {
            val vw = (prep.validW.toFloat() * d.mw / SIDE).let { max(1, Math.round(it)) }
            val vh = (prep.validH.toFloat() * d.mh / SIDE).let { max(1, Math.round(it)) }
            var on = 0
            for (y in 0 until min(vh, d.mh)) for (x in 0 until min(vw, d.mw)) if (d.masks[k * d.mh * d.mw + y * d.mw + x] > 0f) on++
            return on.toFloat() / (vw * vh)
        }

        fun prompt(spec: Spec) {
            out.mkdirs()
            startEnv()
            mem("start")
            val pics = pictures()
            Log.i(TAG, "pictures: ${pics.size}")
            File(out, "images.tsv").writeText("idx\tname\tpresses\n" + pics.joinToString("") { "${it.index}\t${it.file.name}\t${it.presses.size}\n" })
            val dir = File(root, spec.dir)
            var t = System.nanoTime()
            val enc = try {
                open(File(dir, spec.encoder))
            } catch (e: Exception) {
                Log.e(TAG, "ENCODER FAILED to load: ${clean(e.toString())}")
                File(out, "encoder-error.txt").writeText(clean(e.toString()) + "\n")
                decoderOnly(spec, dir)
                return
            }
            val encOpen = ms(t)
            t = System.nanoTime()
            val dec = open(File(dir, spec.decoder))
            val decOpen = ms(t)
            Log.i(TAG, "sessions: encoder create ${f1(encOpen)} ms, decoder create ${f1(decOpen)} ms")
            describe("${spec.name}.encoder", enc)
            describe("${spec.name}.decoder", dec)
            mem("sessions open")
            val timing = StringBuilder()
            timing.append("encoder_create_ms\t${f1(encOpen)}\ndecoder_create_ms\t${f1(decOpen)}\n")

            // Timing on the first picture, first press.
            val first = pics.first()
            val bmp0 = decode(first.file)
            t = System.nanoTime()
            val prep0 = prepare(bmp0, spec.padToSquare)
            val prepMs = ms(t)
            val press0 = first.presses.first()
            val px0 = press0.fx * bmp0.width * prep0.sx
            val py0 = press0.fy * bmp0.height * prep0.sy

            t = System.nanoTime()
            var emb = encode(enc, prep0)
            val encCold = ms(t)
            val warm = ArrayList<Double>()
            repeat(5) {
                emb.close()
                t = System.nanoTime()
                emb = encode(enc, prep0)
                warm += ms(t)
            }
            val embBytes = emb.sumOf { (_, v) -> (v as OnnxTensor).info.let { i -> i.shape.fold(1L) { a, b -> a * b } * i.type.size } }
            Log.i(TAG, "TIME encoder: prepare ${f1(prepMs)} ms, cold run ${f1(encCold)} ms, warm median ${f1(median(warm))} ms (runs ${warm.joinToString { f1(it) }}); create+cold ${f1(encOpen + encCold)} ms; embeddings ${emb.count()} tensors ${embBytes} bytes")
            for ((name, v) in emb) (v as OnnxTensor).info.let { Log.i(TAG, "EMB $name ${it.type} ${it.shape.contentToString()}") }
            mem("encoder warm done")

            t = System.nanoTime()
            val embMap = emb.associate { (k, v) -> k to v }
            val firstDecoded = segment(dec, embMap, px0, py0)
            val decCold = ms(t)
            val decWarm = ArrayList<Double>()
            repeat(10) {
                t = System.nanoTime()
                segment(dec, embMap, px0, py0)
                decWarm += ms(t)
            }
            Log.i(TAG, "TIME decoder: cold run ${f1(decCold)} ms, warm median ${f1(median(decWarm))} ms (runs ${decWarm.joinToString { f1(it) }}); create+cold ${f1(decOpen + decCold)} ms")
            Log.i(TAG, "decoder outputs: candidates=${firstDecoded.count} mask=${firstDecoded.mh}x${firstDecoded.mw} iou=${firstDecoded.iou.joinToString { "%.3f".format(it) }} obj=${firstDecoded.obj}")
            timing.append("prepare_ms\t${f1(prepMs)}\nencoder_cold_run_ms\t${f1(encCold)}\nencoder_warm_ms\t${warm.joinToString(",") { f1(it) }}\nencoder_warm_median_ms\t${f1(median(warm))}\n")
            timing.append("decoder_cold_run_ms\t${f1(decCold)}\ndecoder_warm_ms\t${decWarm.joinToString(",") { f1(it) }}\ndecoder_warm_median_ms\t${f1(median(decWarm))}\nembedding_bytes\t$embBytes\n")
            mem("decoder warm done")
            hold("DURING sessions open and embeddings held")
            emb.close()
            bmp0.recycle()

            // Every picture, every press.
            val press = StringBuilder("model\timg\tpress\ttag\tfx\tfy\tbest\tiou\tobj\tgridArea\tbestAreaFrac\tdecMs\tencMs\n")
            for (pic in pics) {
                val bmp = decode(pic.file)
                val w = bmp.width
                val h = bmp.height
                t = System.nanoTime()
                val prep = prepare(bmp, spec.padToSquare)
                val pm = ms(t)
                t = System.nanoTime()
                val embeddings = encode(enc, prep)
                val embMap = embeddings.associate { (k, v) -> k to v }
                val em = ms(t)
                Log.i(TAG, "pic ${pic.index}: ${w}x${h} prepare ${f1(pm)} ms, encoder ${f1(em)} ms")
                val orig = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
                val mask = ByteArray(w * h)
                pic.presses.forEachIndexed { j, p ->
                    t = System.nanoTime()
                    val d = segment(dec, embMap, p.fx * w * prep.sx, p.fy * h * prep.sy)
                    val dm = ms(t)
                    var best = 0
                    for (k in 1 until d.iou.size) if (d.iou[k] > d.iou[best]) best = k
                    var bestCount = 0
                    for (k in 0 until d.count) {
                        val c = raster(d, k, prep, w, h, mask)
                        if (k == best) bestCount = c
                        writeMask(File(out, "i%03d_p%d_c%d.png".format(pic.index, j, k)), mask, w, h)
                        if (k == best) writeOverlay(File(out, "i%03d_p%d.ov.png".format(pic.index, j)), orig, mask, w, h, p)
                    }
                    val grid = (0 until d.count).joinToString(",") { "%.4f".format(gridArea(d, it, prep)) }
                    val area = "%.5f".format(bestCount.toFloat() / (w * h))
                    press.append("${spec.name}\t${pic.index}\t$j\t${p.tag}\t${p.fx}\t${p.fy}\t$best\t${d.iou.joinToString(",") { "%.4f".format(it) }}\t${d.obj}\t$grid\t$area\t${f1(dm)}\t${f1(em)}\n")
                    Log.i(TAG, "press ${pic.index}.$j: best=$best iou=${d.iou.joinToString { "%.3f".format(it) }} obj=${d.obj} area=$area decoder ${f1(dm)} ms")
                }
                embeddings.close()
                bmp.recycle()
            }
            File(out, "press.tsv").writeText(press.toString())
            mem("pass done")
            File(out, "timing.tsv").writeText(timing.toString())
            enc.close()
            dec.close()
            System.gc()
            Thread.sleep(500)
            hold("AFTER sessions closed")
            mem("final")
        }

        /** The encoder would not load: time the decoder alone, fed zero embeddings of the shapes it declares (timing and layout only, the masks carry no meaning). */
        private fun decoderOnly(spec: Spec, dir: File) {
            var t = System.nanoTime()
            val dec = open(File(dir, spec.decoder))
            val create = ms(t)
            describe("${spec.name}.decoder", dec)
            mem("decoder open")
            val owned = ArrayList<OnnxTensor>()
            val dummies = HashMap<String, OnnxValue>()
            var bytes = 0L
            for ((name, info) in dec.inputInfo) {
                if (name == "input_points" || name == "input_labels" || name == "input_boxes") continue
                val ti = info.info as TensorInfo
                val dims = LongArray(ti.shape.size) { if (ti.shape[it] < 0) 1 else ti.shape[it] }
                val n = dims.fold(1L) { a, b -> a * b }.toInt()
                val tensor = OnnxTensor.createTensor(env, OrtTuning.directFloats(n), dims)
                owned += tensor
                dummies[name] = tensor
                bytes += n * 4L
            }
            val x = 0.5f * SIDE
            t = System.nanoTime()
            val first = segment(dec, dummies, x, x)
            val cold = ms(t)
            val warm = ArrayList<Double>()
            repeat(10) {
                t = System.nanoTime()
                segment(dec, dummies, x, x)
                warm += ms(t)
            }
            Log.i(TAG, "TIME decoder (ZERO embeddings, ${bytes} bytes of them): create ${f1(create)} ms, cold run ${f1(cold)} ms, warm median ${f1(median(warm))} ms (runs ${warm.joinToString { f1(it) }})")
            Log.i(TAG, "decoder outputs: candidates=${first.count} mask=${first.mh}x${first.mw} iou=${first.iou.joinToString { "%.3f".format(it) }} obj=${first.obj}")
            File(out, "timing.tsv").writeText("decoder_create_ms\t${f1(create)}\ndecoder_cold_run_ms\t${f1(cold)}\ndecoder_warm_ms\t${warm.joinToString(",") { f1(it) }}\ndecoder_warm_median_ms\t${f1(median(warm))}\nzero_embedding_bytes\t$bytes\n")
            mem("decoder warm done")
            hold("DURING decoder open (zero embeddings)")
            owned.forEach { it.close() }
            dec.close()
            System.gc()
            Thread.sleep(500)
            hold("AFTER decoder closed")
        }

        // ---- u2netp through the app's CutoutEngine ---------------------------------------------------------------------
        fun u2netp() {
            out.mkdirs()
            startEnv()
            mem("start")
            val file = File(root, U2NETP)
            check(CutoutModelFile.matches(file.readBytes())) { "u2netp.onnx is not the pinned file" }
            val pics = pictures()
            File(out, "images.tsv").writeText("idx\tname\tpresses\n" + pics.joinToString("") { "${it.index}\t${it.file.name}\t${it.presses.size}\n" })
            var t = System.nanoTime()
            val session = open(file)
            val create = ms(t)
            describe("u2netp", session)
            val inputName = session.inputNames.first()
            val outputName = session.outputNames.first()
            val model = MatteModel { input ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, 320, 320)).use { tensor ->
                    session.run(mapOf(inputName to tensor), setOf(outputName)).use { r ->
                        val b = (r.get(outputName).get() as OnnxTensor).floatBuffer
                        FloatArray(b.remaining()).also { b.get(it) }
                    }
                }
            }
            mem("session open")
            val engine = CutoutEngine(model)
            val bmp0 = decode(pics.first().file)
            t = System.nanoTime()
            engine.run(BitmapPixelSource(bmp0))
            val cold = ms(t)
            val warm = ArrayList<Double>()
            repeat(5) {
                t = System.nanoTime()
                engine.run(BitmapPixelSource(bmp0))
                warm += ms(t)
            }
            bmp0.recycle()
            Log.i(TAG, "TIME u2netp: create ${f1(create)} ms, cold run (incl. downsample) ${f1(cold)} ms, warm median ${f1(median(warm))} ms")
            File(out, "timing.tsv").writeText("create_ms\t${f1(create)}\ncold_run_ms\t${f1(cold)}\nwarm_ms\t${warm.joinToString(",") { f1(it) }}\nwarm_median_ms\t${f1(median(warm))}\n")
            mem("warm done")
            hold("DURING session open")
            val rows = StringBuilder("model\timg\tpeak\tcoverage\thasSubject\tareaFrac\tms\n")
            for (pic in pics) {
                val bmp = decode(pic.file)
                val w = bmp.width
                val h = bmp.height
                t = System.nanoTime()
                val r = engine.run(BitmapPixelSource(bmp))
                val m = ms(t)
                val alpha = r.alpha(w, h)
                val mask = ByteArray(w * h)
                var count = 0
                for (i in mask.indices) if ((alpha[i].toInt() and 0xFF) >= 128) { mask[i] = 1; count++ }
                val orig = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
                writeMask(File(out, "i%03d.mask.png".format(pic.index)), mask, w, h)
                writeOverlay(File(out, "i%03d.ov.png".format(pic.index)), orig, mask, w, h, null)
                rows.append("u2netp\t${pic.index}\t${r.peak}\t${r.coverage}\t${r.hasSubject}\t${"%.5f".format(count.toFloat() / (w * h))}\t${f1(m)}\n")
                Log.i(TAG, "pic ${pic.index}: ${w}x${h} ${f1(m)} ms peak=${"%.3f".format(r.peak)} coverage=${"%.3f".format(r.coverage)} hasSubject=${r.hasSubject}")
                bmp.recycle()
            }
            File(out, "press.tsv").writeText(rows.toString())
            mem("pass done")
            session.close()
            System.gc()
            Thread.sleep(500)
            hold("AFTER session closed")
        }

        // ---- files -------------------------------------------------------------------------------------------------------
        private fun writeMask(file: File, mask: ByteArray, w: Int, h: Int) {
            val px = IntArray(w * h) { if (mask[it].toInt() != 0) -1 else 0xFF000000.toInt() }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }

        private fun writeOverlay(file: File, orig: IntArray, mask: ByteArray, w: Int, h: Int, press: Press?) {
            val px = IntArray(w * h)
            for (i in px.indices) {
                val p = orig[i]
                px[i] = if (mask[i].toInt() != 0) {
                    val r = (((p shr 16) and 0xFF) * 0.45f + 255 * 0.55f).toInt()
                    val g = (((p shr 8) and 0xFF) * 0.45f + 40 * 0.55f).toInt()
                    val b = ((p and 0xFF) * 0.45f + 40 * 0.55f).toInt()
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                } else p or (0xFF shl 24)
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }
            if (press != null) {
                val c = Canvas(bmp)
                val r = max(6f, w / 100f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
                paint.color = 0xFF000000.toInt(); paint.strokeWidth = r / 2.2f + 2
                c.drawCircle(press.fx * w, press.fy * h, r, paint)
                paint.color = 0xFFFFFFFF.toInt(); paint.strokeWidth = r / 2.2f
                c.drawCircle(press.fx * w, press.fy * h, r, paint)
            }
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
    }

    private companion object {
        const val TAG = "PromptSeg"
        const val DEFAULT_ROOT = "/data/local/tmp/spike"
        const val U2NETP = "u2netp.onnx"
        const val SIDE = 1024
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        val EDGETAM = Spec("edgetam", "edgetam-int8", "vision_encoder_int8.onnx", "prompt_encoder_mask_decoder_int8.onnx", padToSquare = false)
        val SLIMSAM = Spec("slimsam", "slimsam-q", "vision_encoder_quantized.onnx", "prompt_encoder_mask_decoder_quantized.onnx", padToSquare = true)
    }
}
