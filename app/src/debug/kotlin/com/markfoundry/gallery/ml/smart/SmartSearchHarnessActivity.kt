package com.markfoundry.gallery.ml.smart

import android.app.Activity
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.os.Debug
import android.provider.MediaStore
import android.util.Log
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ArgbImage
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Debug builds only: runs the real CLIP files on the emulator and logs what the unit tests cannot show, under the tag
 * "SmartHarness": the files' inputs and outputs as ONNX Runtime reads them, raw norms, determinism, batch against single,
 * rankings of synthetic images, speed at 2, 4 and 6 threads, text latency, memory. Needs the model files installed.
 * `adb shell am start -n com.markfoundry.gallery/.ml.smart.SmartSearchHarnessActivity --es mode all`
 */
class SmartSearchHarnessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "all"
        thread(name = "smart-harness") {
            try {
                run(mode)
            } catch (e: Throwable) {
                Log.e(TAG, "FAILED", e)
            }
            log("END")
            runOnUiThread { finish() }
        }
    }

    private fun log(s: String) = Log.i(TAG, s)

    private fun f(x: Float) = "%.4f".format(x)

    private fun run(mode: String) {
        val dir = SmartRuntime.get(this).modelsDir
        log("models dir ${dir.path}; missing: ${SmartModelFiles.missing(dir).map { it.name }}")
        log("providers: ${OrtClipSession.providers()}")
        val visionFile = File(dir, SmartModelFiles.VISION.name)
        val textFile = File(dir, SmartModelFiles.TEXT.name)

        val heap0 = Debug.getNativeHeapAllocatedSize()
        var t = System.nanoTime()
        val vision = OrtClipSession.open(visionFile, 4)
        log("vision open ${(System.nanoTime() - t) / 1_000_000} ms, native heap +${(Debug.getNativeHeapAllocatedSize() - heap0) / 1_000_000} MB; ${vision.describe()}")
        val image = OrtImageModel(vision)

        val scenes = scenes()
        val names = scenes.map { it.first }
        fun tensor(imgs: List<ArgbImage>) = FloatArray(imgs.size * ClipPreprocess.FLOATS).also { p ->
            imgs.forEachIndexed { i, img -> ClipPreprocess.write(img, p, i * ClipPreprocess.FLOATS) }
        }
        val singles = scenes.map { (_, img) -> image.embed(tensor(listOf(img)), 1) }
        singles.forEachIndexed { i, v -> log("raw image norm ${names[i]}: ${f(SmartVectors.norm(v))}") }
        val units = singles.map { SmartVectors.normalized(it)!! }

        // Determinism: the same image again.
        val again = SmartVectors.normalized(image.embed(tensor(listOf(scenes[0].second)), 1))!!
        log("determinism: max abs diff ${singles[0].indices.maxOf { kotlin.math.abs(singles[0][it] - image.embed(tensor(listOf(scenes[0].second)), 1)[it]) }}, cosine ${f(SmartVectors.dot(again, units[0]))}")

        // Batch of 8 against one at a time.
        val batch = scenes.take(8)
        val raw = image.embed(tensor(batch.map { it.second }), batch.size)
        val cos = batch.indices.map { i -> SmartVectors.dot(SmartVectors.normalized(raw.copyOfRange(i * 512, (i + 1) * 512))!!, units[i]) }
        log("batch8 vs single cosine: min ${f(cos.min())} mean ${f(cos.average().toFloat())}")

        // Text.
        t = System.nanoTime()
        val textSession = OrtClipSession.open(textFile, 4)
        val tokenizer = ClipTokenizer.load(File(dir, SmartModelFiles.VOCAB.name).readText(), File(dir, SmartModelFiles.MERGES.name).readText())
        log("text open + tokenizer ${(System.nanoTime() - t) / 1_000_000} ms; ${textSession.describe()}")
        val textModel = OrtTextModel(textSession)
        val oneRaw = textModel.embed(tokenizer.encode("a photo of a cat").ids, 1)
        log("raw text norm: ${f(SmartVectors.norm(oneRaw))}; tokens(a photo of a cat)=${tokenizer.encode("a photo of a cat").let { e -> e.ids.take(e.length) }}")
        val text = TextEncoder(tokenizer, textModel)
        val queries = listOf(
            "a red image", "a green image", "a blue image", "christmas tree", "bike", "sunset over the sea", "heart",
            "smiley face", "car", "checkerboard", "static noise", "juice", "qwzx vbnm", "a photo",
        )
        for (q in queries) {
            val v = text.encode(q)!!
            val ranked = units.indices.map { it to SmartVectors.dot(v, units[it]) }.sortedByDescending { it.second }
            val kept = SmartVectors.select(ranked.map { SmartHit(it.first.toLong(), it.second) })
            log("q '$q': top ${ranked.take(3).joinToString { "${names[it.first]} ${f(it.second)}" }}; worst ${f(ranked.last().second)}; shown ${kept.map { names[it.id.toInt()] }}")
        }
        // Text latency (warm), two prompts per query.
        t = System.nanoTime()
        for (q in listOf("dog", "beach at night", "birthday cake", "mountain lake", "city street")) text.encode(q)
        log("text query latency: ${(System.nanoTime() - t) / 5_000_000} ms each")
        text.close()

        if (mode == "all" || mode == "speed") speed(visionFile, scenes.map { it.second }, ::tensor)
        image.close()
        if (mode == "all" || mode == "photos") photos(dir, tokenizer)
    }

    private fun speed(file: File, imgs: List<ArgbImage>, tensor: (List<ArgbImage>) -> FloatArray) {
        val sixteen = List(16) { imgs[it % imgs.size] }
        val pre = System.nanoTime()
        sixteen.forEach { tensor(listOf(it)) }
        log("preprocess: ${(System.nanoTime() - pre) / 16_000_000} ms per image (Kotlin bicubic + normalise)")
        val variants = buildList {
            for (th in listOf(2, 4, 6)) add(Triple(th, 1, false))
            add(Triple(4, 8, false))
            if ("XNNPACK" in OrtClipSession.providers()) add(Triple(4, 1, true))
        }
        for ((threads, b, xnn) in variants) {
            val s = try {
                OrtClipSession.open(file, threads, xnnpack = xnn)
            } catch (e: Exception) {
                log("speed threads=$threads xnnpack=$xnn: could not open (${e.message})")
                continue
            }
            val m = OrtImageModel(s)
            m.embed(tensor(listOf(imgs[0])), 1)
            m.embed(tensor(listOf(imgs[1])), 1)
            val t = System.nanoTime()
            for (chunk in sixteen.chunked(b)) m.embed(tensor(chunk), chunk.size)
            val sec = (System.nanoTime() - t) / 1e9
            log("speed threads=$threads batch=$b xnnpack=$xnn: ${"%.2f".format(16 / sec)} images/s (${"%.0f".format(sec * 1000 / 16)} ms each, preprocessing included)")
            m.close()
        }
    }

    /** The emulator's own photos, through the same thumbnail path as a scan. */
    private fun photos(dir: File, tokenizer: ClipTokenizer) {
        val items = ArrayList<MediaItem>()
        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext() && items.size < 40) {
                items += MediaItem(c.getLong(0), false, "image/jpeg", c.getString(1) ?: "?", 0, DateSource.UNKNOWN, 0, c.getInt(2), c.getInt(3), 0, "", "", false)
            }
        }
        val thumbs = MediaStoreThumbs(this)
        val loaded = items.mapNotNull { item ->
            val img = thumbs.load(item)
            log("thumb ${item.name} (${item.width}x${item.height}) -> ${img?.let { "${it.width}x${it.height}" } ?: "unreadable"}; uri ${ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, item.id)}")
            img?.let { item to it }
        }
        if (loaded.isEmpty()) return
        val enc = ImageEncoder(OrtImageModel(OrtClipSession.open(File(dir, SmartModelFiles.VISION.name), 4)))
        val vecs = enc.encode(loaded.map { it.second })
        enc.close()
        val text = TextEncoder(tokenizer, OrtTextModel(OrtClipSession.open(File(dir, SmartModelFiles.TEXT.name), 4)))
        for (q in listOf("a blue app icon", "a green icon", "a black icon", "a white square", "bike", "christmas", "juice", "car", "qwzx vbnm", "asdfgh", "blorp zint")) {
            val v = text.encode(q)!!
            val ranked = loaded.indices.map { it to SmartVectors.dot(v, vecs[it]!!) }.sortedByDescending { it.second }
            val kept = SmartVectors.select(ranked.map { SmartHit(it.first.toLong(), it.second) })
            log("photos q '$q': top ${ranked.take(3).joinToString { "${loaded[it.first].first.name} ${f(it.second)}" }}; worst ${f(ranked.last().second)}; shown ${kept.size}")
        }
        text.close()
    }

    /** Solid colours, patterns and simple drawings CLIP should recognise, 400 x 300. */
    private fun scenes(): List<Pair<String, ArgbImage>> {
        fun draw(name: String, bg: Int, paint: (Canvas) -> Unit): Pair<String, ArgbImage> {
            val bmp = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(bg)
            paint(c)
            val px = IntArray(400 * 300)
            bmp.getPixels(px, 0, 400, 0, 0, 400, 300)
            bmp.recycle()
            return name to ArgbImage(400, 300, px)
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        return listOf(
            draw("red", Color.rgb(220, 20, 20)) {},
            draw("green", Color.rgb(20, 180, 40)) {},
            draw("blue", Color.rgb(20, 40, 220)) {},
            draw("white", Color.WHITE) {},
            draw("black", Color.BLACK) {},
            draw("checker", Color.WHITE) { c ->
                p.color = Color.BLACK
                for (y in 0 until 6) for (x in 0 until 8) if ((x + y) % 2 == 0) c.drawRect(x * 50f, y * 50f, x * 50f + 50, y * 50f + 50, p)
            },
            draw("noise", Color.GRAY) { c ->
                val r = Random(1)
                for (i in 0 until 6000) {
                    p.color = Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
                    c.drawRect(r.nextInt(400).toFloat(), r.nextInt(300).toFloat(), r.nextInt(400) + 4f, r.nextInt(300) + 4f, p)
                }
            },
            draw("tree", Color.rgb(235, 240, 250)) { c ->
                p.color = Color.rgb(110, 70, 30)
                c.drawRect(185f, 240f, 215f, 290f, p)
                p.color = Color.rgb(20, 120, 40)
                for ((top, half, base) in listOf(Triple(30f, 70f, 120f), Triple(80f, 100f, 180f), Triple(130f, 130f, 245f))) {
                    c.drawPath(Path().apply { moveTo(200f, top); lineTo(200f - half, base); lineTo(200f + half, base); close() }, p)
                }
                p.color = Color.rgb(250, 210, 30)
                c.drawCircle(200f, 30f, 14f, p)
                for ((x, y, col) in listOf(Triple(170f, 150f, Color.RED), Triple(230f, 200f, Color.BLUE), Triple(190f, 220f, Color.RED), Triple(215f, 110f, Color.YELLOW))) {
                    p.color = col
                    c.drawCircle(x, y, 8f, p)
                }
            },
            draw("bicycle", Color.WHITE) { c ->
                p.style = Paint.Style.STROKE
                p.strokeWidth = 8f
                p.color = Color.BLACK
                c.drawCircle(110f, 200f, 60f, p)
                c.drawCircle(290f, 200f, 60f, p)
                p.color = Color.rgb(200, 30, 30)
                val frame = Path().apply {
                    moveTo(110f, 200f); lineTo(180f, 200f); lineTo(250f, 120f); lineTo(150f, 120f); close()
                    moveTo(180f, 200f); lineTo(140f, 100f); moveTo(250f, 120f); lineTo(290f, 200f); moveTo(250f, 120f); lineTo(240f, 90f)
                }
                c.drawPath(frame, p)
                p.color = Color.BLACK
                c.drawLine(120f, 100f, 160f, 100f, p)
                c.drawLine(225f, 90f, 260f, 85f, p)
                p.style = Paint.Style.FILL
            },
            draw("sunset", Color.rgb(250, 140, 60)) { c ->
                p.color = Color.rgb(255, 220, 80)
                c.drawCircle(200f, 170f, 50f, p)
                p.color = Color.rgb(30, 60, 120)
                c.drawRect(0f, 170f, 400f, 300f, p)
                p.color = Color.rgb(255, 190, 90)
                for (i in 0 until 5) c.drawRect(150f + i * 6, 180f + i * 18, 250f - i * 6, 186f + i * 18, p)
            },
            draw("heart", Color.WHITE) { c ->
                p.color = Color.rgb(220, 20, 60)
                val h = Path()
                for (i in 0..200) {
                    val a = Math.PI * 2 * i / 200
                    val x = 16 * sin(a).let { it * it * it }
                    val y = 13 * cos(a) - 5 * cos(2 * a) - 2 * cos(3 * a) - cos(4 * a)
                    val px = (200 + x * 8).toFloat()
                    val py = (140 - y * 8).toFloat()
                    if (i == 0) h.moveTo(px, py) else h.lineTo(px, py)
                }
                c.drawPath(h, p)
            },
            draw("smiley", Color.rgb(240, 240, 240)) { c ->
                p.color = Color.rgb(255, 210, 0)
                c.drawCircle(200f, 150f, 120f, p)
                p.color = Color.BLACK
                c.drawCircle(160f, 115f, 15f, p)
                c.drawCircle(240f, 115f, 15f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 10f
                c.drawArc(130f, 110f, 270f, 220f, 20f, 140f, false, p)
                p.style = Paint.Style.FILL
            },
            draw("car", Color.rgb(200, 225, 245)) { c ->
                p.color = Color.rgb(90, 90, 90)
                c.drawRect(0f, 230f, 400f, 300f, p)
                p.color = Color.rgb(200, 20, 20)
                c.drawRoundRect(60f, 150f, 340f, 215f, 18f, 18f, p)
                c.drawPath(Path().apply { moveTo(120f, 150f); lineTo(160f, 100f); lineTo(260f, 100f); lineTo(300f, 150f); close() }, p)
                p.color = Color.rgb(170, 210, 240)
                c.drawPath(Path().apply { moveTo(135f, 148f); lineTo(165f, 110f); lineTo(205f, 110f); lineTo(205f, 148f); close() }, p)
                c.drawPath(Path().apply { moveTo(215f, 148f); lineTo(215f, 110f); lineTo(255f, 110f); lineTo(285f, 148f); close() }, p)
                p.color = Color.BLACK
                c.drawCircle(120f, 215f, 32f, p)
                c.drawCircle(280f, 215f, 32f, p)
            },
        )
    }

    private companion object {
        const val TAG = "SmartHarness"
    }
}
