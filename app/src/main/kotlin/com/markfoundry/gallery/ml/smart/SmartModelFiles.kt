package com.markfoundry.gallery.ml.smart

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The five files Smart search needs: OpenAI CLIP ViT-B/32, int8 ONNX exports by Xenova on Hugging Face
 * (`Xenova/clip-vit-base-patch32`), MIT licence. About 150 MB, so they are not in the app: it downloads them after
 * the user agrees (`ml/ModelCatalog`, docs/models.md section 10), or the user adds them in Settings > Smart search.
 * Only files with exactly these sizes and SHA-256 are kept (docs/SMART-SEARCH.md).
 */
object SmartModelFiles {
    data class Pin(val name: String, val bytes: Long, val sha256: String)

    val VISION = Pin("vision_model_quantized.onnx", 89_117_001, "583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299")
    val TEXT = Pin("text_model_quantized.onnx", 64_504_507, "73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a")
    val VOCAB = Pin("vocab.json", 862_328, "5047b556ce86ccaf6aa22b3ffccfc52d391ea4accdab9c2f2407da5b742d4363")
    val MERGES = Pin("merges.txt", 524_619, "9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a")
    val PREPROCESSOR = Pin("preprocessor_config.json", 520, "6f638fb9401a6d6296feff533ee7efe657b787c49f954f82f5906b36ef2a1b1f")

    val ALL = listOf(VISION, TEXT, VOCAB, MERGES, PREPROCESSOR)
    val TOTAL_BYTES: Long = ALL.sumOf { it.bytes }

    /** Stamped in the index: vectors made by another image model cannot be compared with this one's. */
    val MODEL_ID: String = VISION.sha256

    fun pin(name: String): Pin? = ALL.firstOrNull { it.name == name }

    /** The pins whose file in [dir] is missing or not the pinned size (a file of the right size was verified when copied). */
    fun missing(dir: File, pins: List<Pin> = ALL): List<Pin> = pins.filter { val f = File(dir, it.name); !f.isFile || f.length() != it.bytes }
}

/** A file the user picked: its name, its size if the provider said, and how to read it. */
class SmartSource(val name: String, val size: Long?, val open: () -> InputStream?)

/** How an install ended. [Wrong]: a file with a pinned name but other contents (deleted again). */
sealed interface InstallResult {
    data object Ready : InstallResult
    data class Missing(val names: List<String>) : InstallResult
    data class Wrong(val name: String) : InstallResult
    data class Failed(val message: String) : InstallResult
    data object Cancelled : InstallResult
}

/**
 * Copies the picked files into the app's model folder. Pure java.io, so it is unit tested: each file is written to
 * `<name>.part` while its SHA-256 is computed, is refused as soon as it is longer than its pin, is fsynced and renamed
 * only when size and checksum match, and is deleted on any failure or cancel. Files already installed are kept.
 */
object SmartInstall {
    private const val CHUNK = 256 * 1024

    /** For each pinned file not yet in [dir], the picked file of that name (the one of the pinned size if several). */
    fun choose(
        dir: File,
        picked: List<SmartSource>,
        pins: List<SmartModelFiles.Pin> = SmartModelFiles.ALL,
    ): Pair<List<Pair<SmartModelFiles.Pin, SmartSource>>, List<String>> {
        val need = SmartModelFiles.missing(dir, pins)
        val chosen = ArrayList<Pair<SmartModelFiles.Pin, SmartSource>>()
        val missing = ArrayList<String>()
        for (pin in need) {
            val same = picked.filter { it.name == pin.name }
            val src = same.firstOrNull { it.size == pin.bytes } ?: same.firstOrNull()
            if (src == null) missing += pin.name else chosen += pin to src
        }
        return chosen to missing
    }

    /** Bytes [install] will copy for [chosen]. */
    fun bytesToCopy(chosen: List<Pair<SmartModelFiles.Pin, SmartSource>>): Long = chosen.sumOf { it.first.bytes }

    /**
     * Copies [picked] into [dir]. [onProgress] gets bytes copied so far and the total; [cancelled] is polled between
     * chunks. Ready only when every pinned file is in place afterwards.
     */
    fun install(
        dir: File,
        picked: List<SmartSource>,
        cancelled: () -> Boolean = { false },
        pins: List<SmartModelFiles.Pin> = SmartModelFiles.ALL,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): InstallResult {
        val (chosen, missing) = choose(dir, picked, pins)
        if (missing.isNotEmpty()) return InstallResult.Missing(missing)
        if (!dir.isDirectory && !dir.mkdirs()) return InstallResult.Failed("The model folder could not be made")
        val total = bytesToCopy(chosen)
        var copied = 0L
        onProgress(0, total)
        for ((pin, src) in chosen) {
            if (src.size != null && src.size != pin.bytes) return InstallResult.Wrong(pin.name)
            val part = File(dir, pin.name + ".part")
            val result = try {
                val input = src.open() ?: return InstallResult.Failed("${pin.name} could not be opened")
                input.use { copy(it, part, pin, cancelled) { n -> onProgress(copied + n, total) } }
            } catch (e: IOException) {
                part.delete()
                return InstallResult.Failed("${pin.name} could not be copied: ${e.message ?: "read error"}")
            }
            if (result != null) {
                part.delete()
                return result
            }
            if (!part.renameTo(File(dir, pin.name))) {
                part.delete()
                return InstallResult.Failed("${pin.name} could not be saved")
            }
            copied += pin.bytes
            onProgress(copied, total)
        }
        val left = SmartModelFiles.missing(dir, pins)
        return if (left.isEmpty()) InstallResult.Ready else InstallResult.Missing(left.map { it.name })
    }

    /** Null when [part] now holds exactly [pin]; otherwise why not (the caller deletes it). */
    private fun copy(input: InputStream, part: File, pin: SmartModelFiles.Pin, cancelled: () -> Boolean, onBytes: (Long) -> Unit): InstallResult? {
        val digest = MessageDigest.getInstance("SHA-256")
        var n = 0L
        FileOutputStream(part).use { out ->
            val buf = ByteArray(CHUNK)
            while (true) {
                if (cancelled()) return InstallResult.Cancelled
                val r = input.read(buf)
                if (r < 0) break
                n += r
                if (n > pin.bytes) return InstallResult.Wrong(pin.name)
                digest.update(buf, 0, r)
                out.write(buf, 0, r)
                onBytes(n)
            }
            out.flush()
            out.fd.sync()
        }
        if (n != pin.bytes) return InstallResult.Wrong(pin.name)
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return if (hex == pin.sha256) null else InstallResult.Wrong(pin.name)
    }

    /** SHA-256 of a whole file, streamed (the once-per-process check before a model is loaded). */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(CHUNK)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
