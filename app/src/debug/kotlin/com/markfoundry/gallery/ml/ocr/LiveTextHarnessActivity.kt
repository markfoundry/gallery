package com.markfoundry.gallery.ml.ocr

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Debug
import android.util.Log
import com.markfoundry.gallery.data.SqliteTextIndexStore
import com.markfoundry.gallery.data.TextRecord
import com.markfoundry.gallery.domain.TextSearch
import com.markfoundry.gallery.ml.ArgbImage
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.min
import kotlin.random.Random

/**
 * Debug builds only: runs the real PP-OCRv4 files on the emulator and logs what the unit tests cannot show, under the tag
 * "LiveTextHarness". `files`: reads every image in the app's external files folder `lt/` (`name.png` with the lines it
 * should read in `name.txt`) and prints what was recognised, line by line, with the edit distance to the expected line and
 * the time. `store`: 50,000 synthetic rows through the real SQLite file, the snapshot and a search, timed; the file is deleted
 * afterwards. Release builds do not have this class. The models are downloaded on request, so `files` needs them in place:
 * `adb shell run-as com.markfoundry.gallery` can copy the two approved files into `no_backup/models/ppocr-v4/` (docs/LIVE-TEXT.md
 * section 12); without them it says so and stops.
 * `adb shell am start -n com.markfoundry.gallery/.ml.ocr.LiveTextHarnessActivity --es mode files`
 */
class LiveTextHarnessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "files"
        thread(name = "livetext-harness") {
            try {
                when (mode) {
                    "files" -> files()
                    "store" -> store()
                    else -> log("unknown mode $mode")
                }
            } catch (e: Throwable) {
                Log.e(TAG, "FAILED", e)
            }
            log("END")
            runOnUiThread { finish() }
        }
    }

    private fun log(s: String) = Log.i(TAG, s)

    private fun files() {
        val dir = File(getExternalFilesDir(null), "lt")
        val images = dir.listFiles { f -> f.extension in setOf("png", "jpg", "jpeg") }?.sortedBy { it.name }.orEmpty()
        log("folder ${dir.path}: ${images.size} images")
        val runtime = LiveTextRuntime.get(this)
        if (!runtime.ocr.available()) {
            log("the Live Text model files are not in no_backup/models/ppocr-v4 (or are not the approved files): nothing to read with")
            return
        }
        var exactLines = 0
        var expectedLines = 0
        var charsRight = 0
        var charsTotal = 0
        for (round in 1..2) {
            for (f in images) {
                val image = load(f) ?: run { log("${f.name}: could not be decoded"); continue }
                val t = System.nanoTime()
                val result = runBlockingUse(runtime, image)
                val ms = (System.nanoTime() - t) / 1_000_000
                log("round $round ${f.name} ${image.width}x${image.height}: ${result.lines.size} lines in $ms ms")
                if (round == 2) continue
                val expected = File(dir, f.nameWithoutExtension + ".txt").takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }.orEmpty()
                result.lines.forEachIndexed { i, l ->
                    val q = l.quad
                    log("  LINE %02d score=%.3f box=(%.2f,%.2f)-(%.2f,%.2f) text=[%s]".format(i, l.score, q.tl.x, q.tl.y, q.br.x, q.br.y, l.text))
                }
                for (e in expected) {
                    val best = result.lines.minByOrNull { distance(it.text, e) }
                    val d = best?.let { distance(it.text, e) } ?: e.length
                    expectedLines++
                    charsTotal += e.length
                    charsRight += (e.length - d).coerceAtLeast(0)
                    if (d == 0) exactLines++
                    log("  EXPECT [%s] -> %s (edit distance %d)".format(e, best?.let { "[${it.text}]" } ?: "nothing", d))
                }
                val extra = result.lines.filter { l -> expected.none { distance(l.text, it) <= it.length / 2 } }
                if (extra.isNotEmpty()) log("  EXTRA lines not matching any expected line: ${extra.map { it.text }}")
            }
        }
        log("SUMMARY exact lines $exactLines of $expectedLines; characters right $charsRight of $charsTotal")
        log("native heap ${Debug.getNativeHeapAllocatedSize() / 1_000_000} MB")
    }

    private fun runBlockingUse(runtime: LiveTextRuntime, image: ArgbImage): OcrResult = kotlinx.coroutines.runBlocking {
        runtime.ocr.use { it.recognize(image) } ?: OcrResult(emptyList())
    }

    private fun load(f: File): ArgbImage? {
        val bmp = BitmapFactory.decodeFile(f.path) ?: return null
        val scale = min(1f, OcrTuning.DECODE_LONG_SIDE.toFloat() / maxOf(bmp.width, bmp.height))
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        val px = IntArray(scaled.width * scaled.height)
        scaled.getPixels(px, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        return ArgbImage(scaled.width, scaled.height, px)
    }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /** 50,000 photos, 30% with about 150 characters of text, through the real file and a search. */
    private fun store() {
        val s = SqliteTextIndexStore(this)
        s.clear()
        val words = listOf("invoice", "total", "amount", "password", "wifi", "ticket", "gate", "boarding", "menu", "coffee", "receipt", "address", "street", "meeting", "agenda", "passport", "number", "hello", "world", "cake")
        val rnd = Random(7)
        fun text() = (0 until 22).joinToString(" ") { words[rnd.nextInt(words.size)] + rnd.nextInt(1000) }.take(150)
        var t = System.nanoTime()
        s.put((1..50_000L).map { id -> TextRecord(id, 1L, if (id % 10 < 3) text() else "", if (id % 10 < 3) 4 else 0) }.also { })
        log("put 50,000 rows (15,000 with text) in ${(System.nanoTime() - t) / 1_000_000} ms; file ${s.sizeBytes() / 1_000_000} MB; counts ${s.counts()}")
        t = System.nanoTime()
        val snap = s.snapshot()
        log("snapshot of ${snap.ids.size} texts loaded in ${(System.nanoTime() - t) / 1_000_000} ms")
        for (q in listOf("pass", "invoice 12", "wifi gate", "zzzq")) {
            val tokens = TextSearch.tokens(q)
            t = System.nanoTime()
            val hits = snap.search(tokens, null)
            val ms = (System.nanoTime() - t) / 1_000_000.0
            val raw = s.raw(hits.take(30).map { it.id })
            log("search '$q': ${hits.size} hits in %.1f ms, excerpts for ${raw.size} in %.1f ms total".format(ms, (System.nanoTime() - t) / 1_000_000.0))
        }
        t = System.nanoTime()
        val markers = s.markers()
        log("markers ${markers.size} in ${(System.nanoTime() - t) / 1_000_000} ms")
        s.clear()
        log("cleared; file exists ${s.exists()}")
    }

    private companion object {
        const val TAG = "LiveTextHarness"
    }
}
