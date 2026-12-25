package com.markfoundry.gallery.ml

import com.markfoundry.gallery.ml.smart.SmartModelFiles
import com.markfoundry.gallery.net.HostPolicy
import com.markfoundry.gallery.net.RemoteFile
import java.security.MessageDigest

/** One file of a model: its name on disk, exact size and SHA-256, and the https address it is fetched from. */
typealias ModelFile = RemoteFile

/** The features that need a downloadable model. The face models of People stay inside the app and are not in the catalogue. */
enum class ModelFeature(val title: String) {
    SMART_SEARCH("Smart search"),
    LIVE_TEXT("Live Text"),
    CUTOUT("Cutout"),
}

/**
 * A model the app can download after the user says yes: what it is for, its licence, where its files go ([dir], under the
 * app's no-backup folder) and each file with the size and SHA-256 that is checked before it is kept.
 */
data class CatalogModel(
    val id: String,
    val title: String,
    val purpose: String,
    /** The licence text in `res/raw` (without `.txt`) and its name, as `OpenSourceLicences` shows them. */
    val licenceFile: String,
    val licenceName: String,
    val dir: String,
    val files: List<ModelFile>,
    val requiredFor: List<ModelFeature>,
    /** The hosts the source hands a download on to (its CDN), as they read on the consent sheet. All are on the host list. */
    val cdnHosts: List<String> = emptyList(),
) {
    val totalBytes: Long get() = files.sumOf { it.bytes }

    /** The hosts the files are fetched from, as the consent sheet names them (the CDN hosts they redirect to are not listed). */
    val hosts: List<String> get() = files.mapNotNull { HostPolicy.hostOf(it.url) }.distinct()

    /**
     * What consent is recorded under: the id plus a digest of every file's name, size, SHA-256 and address. A catalogue change
     * (another address, another pin, a file added) is another key, so an old "yes" does not carry over to files the user was
     * never told about; the sheet asks again. Fields are length-prefixed, so none can run into the next.
     */
    val consentKey: String
        get() {
            val digest = MessageDigest.getInstance("SHA-256")
            for (f in files) for (field in listOf(f.name, f.bytes.toString(), f.sha256, f.url)) digest.update("${field.length}:$field;".toByteArray(Charsets.UTF_8))
            return "$id@" + digest.digest().joinToString("") { "%02x".format(it) }.take(KEY_DIGEST_CHARS)
        }

    fun file(name: String): ModelFile? = files.firstOrNull { it.name == name }

    private companion object {
        const val KEY_DIGEST_CHARS = 16
    }
}

/**
 * Every model the app can download, with exact pins. The sizes and SHA-256 are the files the owner approved (docs/models.md);
 * a file that differs in either is refused and deleted, so a changed file on the server can only make a download fail, never
 * install something else. Addresses were checked with HEAD requests (sizes and ETags) on 25 Dec 2026.
 */
object ModelCatalog {
    private val HUGGING_FACE_CDN = listOf("*.hf.co", "*.huggingface.co")
    private const val CLIP_BASE = "https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/main/"

    /** Smart search: CLIP ViT-B/32 int8, five files. Pins come from [SmartModelFiles], the one list the app already checks. */
    val CLIP = CatalogModel(
        id = "clip-vit-b32",
        title = "Smart search model",
        purpose = "Lets Smart search find photos by what is in them, like bike or Christmas tree. CLIP ViT-B/32 by OpenAI, int8.",
        licenceFile = "licence_mit_clip",
        licenceName = "MIT License (OpenAI CLIP)",
        // The folder Smart search has always used, so files added from a folder and files downloaded sit together.
        dir = "smartsearch/models",
        files = SmartModelFiles.ALL.map { pin ->
            val path = if (pin.name.endsWith(".onnx")) "onnx/${pin.name}" else pin.name
            ModelFile(pin.name, pin.bytes, pin.sha256, CLIP_BASE + path)
        },
        requiredFor = listOf(ModelFeature.SMART_SEARCH),
        cdnHosts = HUGGING_FACE_CDN,
    )

    /** Live Text: the PP-OCRv4 text detector and recognizer (Chinese and English), ONNX by RapidOCR. */
    val OCR = CatalogModel(
        id = "ppocr-v4",
        title = "Live Text model",
        purpose = "Lets Live Text find and read the text in a photo. PP-OCRv4 detector and recognizer, ONNX by RapidOCR.",
        licenceFile = "licence_apache_2_0",
        licenceName = "Apache License 2.0",
        dir = "models/ppocr-v4",
        files = listOf(
            ModelFile(
                "ocr_det.onnx", 4_745_517, "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9",
                "https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx",
            ),
            ModelFile(
                "ocr_rec.onnx", 10_857_958, "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b",
                "https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx",
            ),
        ),
        requiredFor = listOf(ModelFeature.LIVE_TEXT),
        cdnHosts = HUGGING_FACE_CDN,
    )

    /** Cutout: U2-Net small, the `u2netp` ONNX of the rembg project. */
    val CUTOUT = CatalogModel(
        id = "u2netp",
        title = "Cutout model",
        purpose = "Lets Cutout lift a subject out of a photo. U2-Net small, from the rembg project.",
        licenceFile = "licence_apache_2_0",
        licenceName = "Apache License 2.0",
        dir = "models/u2netp",
        files = listOf(
            ModelFile(
                "u2netp.onnx", 4_574_861, "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8",
                "https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx",
            ),
        ),
        requiredFor = listOf(ModelFeature.CUTOUT),
        cdnHosts = listOf("objects.githubusercontent.com", "release-assets.githubusercontent.com"),
    )

    val all: List<CatalogModel> = listOf(CLIP, OCR, CUTOUT)

    fun byId(id: String): CatalogModel? = all.firstOrNull { it.id == id }

    fun forFeature(feature: ModelFeature): CatalogModel? = all.firstOrNull { feature in it.requiredFor }
}
