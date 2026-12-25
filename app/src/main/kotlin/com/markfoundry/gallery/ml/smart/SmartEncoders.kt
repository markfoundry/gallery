package com.markfoundry.gallery.ml.smart

import com.markfoundry.gallery.domain.MediaKind
import com.markfoundry.gallery.domain.QueryParser
import com.markfoundry.gallery.domain.Term
import com.markfoundry.gallery.ml.ArgbImage
import java.util.Locale

/** The image half of CLIP: [n] images as NCHW floats ([ClipPreprocess.FLOATS] each) in, n x 512 floats out. */
interface ImageModel : AutoCloseable {
    fun embed(pixels: FloatArray, n: Int): FloatArray
}

/** The text half: [n] rows of [ClipTokenizer.CONTEXT] token ids in, n x 512 floats out. */
interface TextModel : AutoCloseable {
    fun embed(ids: LongArray, n: Int): FloatArray
}

/**
 * Thumbnails to unit vectors, [modelBatch] images per model run. The exported model quantises its activations per run
 * (`DynamicQuantizeLinear` over the whole batch), so an image's vector depends slightly on what it shares a run with;
 * docs/SMART-SEARCH.md has the measured difference and why the scan runs one image at a time.
 */
class ImageEncoder(private val model: ImageModel, private val modelBatch: Int = SmartTuning.MODEL_BATCH) : AutoCloseable {
    fun encode(images: List<ArgbImage>): List<FloatArray?> {
        val out = ArrayList<FloatArray?>(images.size)
        for (chunk in images.chunked(modelBatch.coerceAtLeast(1))) {
            val pixels = scratch(chunk.size)
            chunk.forEachIndexed { i, img -> ClipPreprocess.write(img, pixels, i * ClipPreprocess.FLOATS) }
            val raw = model.embed(pixels, chunk.size)
            for (i in chunk.indices) out += SmartVectors.normalized(raw.copyOfRange(i * SmartVectors.DIM, (i + 1) * SmartVectors.DIM))
        }
        return out
    }

    /** The model's input for one run, kept between runs: 600 KB a photo, and a scan makes one run per photo. */
    private var pixelBuffer: FloatArray? = null

    private fun scratch(images: Int): FloatArray {
        val need = images * ClipPreprocess.FLOATS
        return pixelBuffer?.takeIf { it.size >= need } ?: FloatArray(maxOf(need, modelBatch.coerceAtLeast(1) * ClipPreprocess.FLOATS)).also { pixelBuffer = it }
    }

    override fun close() = model.close()
}

/** A query to one unit vector: both prompts in one run (always padded to 77), each normalised, averaged, normalised. */
class TextEncoder(private val tokenizer: ClipTokenizer, private val model: TextModel) : AutoCloseable {
    fun encode(query: String): FloatArray? {
        val prompts = SmartQuery.prompts(query)
        if (prompts.isEmpty()) return null
        val ids = LongArray(prompts.size * ClipTokenizer.CONTEXT)
        prompts.forEachIndexed { i, p -> tokenizer.encode(p).ids.copyInto(ids, i * ClipTokenizer.CONTEXT) }
        val raw = model.embed(ids, prompts.size)
        val each = prompts.indices.map { raw.copyOfRange(it * SmartVectors.DIM, (it + 1) * SmartVectors.DIM) }
        return SmartVectors.ensemble(*each.toTypedArray())
    }

    /** Whether the query has a word the model knows whole; see [SmartTuning.FLOOR_UNKNOWN_WORDS]. */
    fun knowsAWord(query: String): Boolean = tokenizer.knowsAWord(query)

    override fun close() = model.close()
}

/** What typed text Smart search takes, and how it becomes prompts. Pure. */
object SmartQuery {
    private val extension = Regex("""\.[a-z0-9]{2,5}$""")
    private val cameraName = Regex("""^(img|vid|pxl|dsc|dscn|dscf|mvimg|wp|screenshot|screen|photo|video|signal|whatsapp)[_-].*""")
    private val longNumber = Regex("""\d{4,}""")
    private val alreadyPrompt = Regex("""^(a |an )?(photo|picture|image|pic) of .+""")

    /** The typed text, cleaned the way the prompts use it. */
    fun clean(text: String): String = text.trim().replace(Regex("""\s+"""), " ")

    /** "a photo of {q}" and the query as typed; just the query when it already says "a photo of". */
    fun prompts(text: String): List<String> {
        val q = clean(text)
        if (q.isEmpty() || q.none { it.isLetterOrDigit() }) return emptyList()
        if (alreadyPrompt.matches(q.lowercase(Locale.ROOT))) return listOf(q)
        return listOf(SmartTuning.PROMPT.format(q), q).distinct()
    }

    /**
     * Whether to offer "Photos that look like ...": 2+ characters with a letter in them, not a file name ("IMG_2041",
     * "beach.jpg", a long number) and not only dates or kinds the normal search already understands ("december 2023",
     * "videos", "last week").
     */
    fun looksLikeContent(text: String): Boolean {
        val q = clean(text).lowercase(Locale.ROOT)
        if (q.length < SmartTuning.MIN_QUERY_CHARS || q.none { it.isLetter() }) return false
        val words = q.split(' ')
        if (words.any { extension.containsMatchIn(it) || cameraName.matches(it) || longNumber.containsMatchIn(it) }) return false
        return QueryParser.parse(q, Locale.ENGLISH).any { it is Term.Word }
    }

    /** True when [text] has letters outside the Latin script (Smart search understands English only). */
    fun nonLatin(text: String): Boolean = text.any { it.isLetter() && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }

    /**
     * The non-word terms of the typed text (kinds and dates) that still filter Smart results ("bike videos"). "Big",
     * "large" and "huge" describe what is in the photo here ("big wave"), not the file size, so they go to the model.
     */
    fun filterTerms(text: String): List<Term> = QueryParser.parse(text).filterNot { it is Term.Word || it.isSize() }

    /** What the model is given: the typed words without the kinds and dates [filterTerms] keeps ("bike videos" is "bike"). */
    fun modelText(text: String): String = QueryParser.parse(text)
        .mapNotNull { if (it is Term.Word) it.text else if (it.isSize()) "big" else null }
        .joinToString(" ")

    private fun Term.isSize() = this is Term.Kind && kind == MediaKind.LARGE
}
