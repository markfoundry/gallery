package com.markfoundry.gallery.ml

import com.markfoundry.gallery.net.ModelDownloader
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** What is on disk for one model: every file in place, some or none of them, or a file that cannot be the pinned one. */
sealed interface ModelDisk {
    data object Ready : ModelDisk
    data class Missing(val have: Int, val of: Int) : ModelDisk
    data class Corrupt(val names: List<String>) : ModelDisk
}

/**
 * The one place that answers "is model X there?" and hands out its files. Pure java.io over the app's no-backup folder
 * ([root]): a model's files are in `root/<dir>`. A file counts, and [file] hands it out, only when it has its exact pinned
 * size AND its pinned SHA-256: the hash is computed the first time the file is looked at in this process and remembered by
 * path, size and modification time, so a changed file is hashed again (the first look at 89 MB takes about a second, so call
 * from a background thread). The downloader and the install also check the hash before a file gets its final name, and
 * [verify] checks it again on request. Features ask for a file through [file] (or [BundledOrDownloaded]), never by path.
 */
class ModelStore(
    private val root: File,
    private val models: List<CatalogModel> = ModelCatalog.all,
    private val hash: (File) -> String = ModelDownloader::sha256,
) {
    /** Files already hashed in this process and found to be the pinned ones: path to "size:modified". */
    private val trusted = ConcurrentHashMap<String, String>()

    sealed interface Verdict {
        /** Every file that is there matches its SHA-256. */
        data object Verified : Verdict

        /** Nothing of this model is on disk. */
        data object Absent : Verdict

        /** These files did not match and were deleted. */
        data class Damaged(val names: List<String>) : Verdict
    }

    fun dir(model: CatalogModel): File = File(root, model.dir)

    fun diskState(model: CatalogModel): ModelDisk {
        val dir = dir(model)
        val corrupt = ArrayList<String>()
        var have = 0
        for (f in model.files) {
            val file = File(dir, f.name)
            when {
                !file.isFile -> Unit
                file.length() == f.bytes && matches(file, f.sha256) -> have++
                else -> corrupt += f.name
            }
        }
        return when {
            corrupt.isNotEmpty() -> ModelDisk.Corrupt(corrupt)
            have == model.files.size -> ModelDisk.Ready
            else -> ModelDisk.Missing(have, model.files.size)
        }
    }

    /** The file [name] of [model] when it is in place with its pinned size and SHA-256; null otherwise (missing or not the pinned file). */
    fun file(model: CatalogModel, name: String): File? {
        val pin = model.file(name) ?: return null
        return File(dir(model), name).takeIf { it.isFile && it.length() == pin.bytes && matches(it, pin.sha256) }
    }

    /** True when [file] has the SHA-256 [expected]; hashed once per path, size and modification time, then remembered. */
    private fun matches(file: File, expected: String): Boolean {
        val stamp = "${file.length()}:${file.lastModified()}"
        val key = file.path
        if (trusted[key] == stamp) return true
        val ok = try {
            hash(file).equals(expected, ignoreCase = true)
        } catch (_: IOException) {
            false
        }
        if (ok) trusted[key] = stamp else trusted.remove(key)
        return ok
    }

    /** Everything this model holds on disk: files, unfinished downloads and their records. */
    fun bytesOnDisk(model: CatalogModel): Long = dir(model).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Just the unfinished downloads (`.dl`) and their records; the `.part` of files being added from a folder is not one. */
    fun partialBytes(model: CatalogModel): Long = dir(model).walkTopDown()
        .filter { it.isFile && (it.name.endsWith(ModelDownloader.PART) || it.name.endsWith(ModelDownloader.PART_RECORD)) }
        .sumOf { it.length() }

    fun totalBytes(): Long = models.sumOf(::bytesOnDisk)

    /** Hashes every file of [model] that is on disk and deletes the ones that do not match the catalogue. */
    fun verify(model: CatalogModel, hash: (File) -> String = ModelDownloader::sha256): Verdict {
        val damaged = ArrayList<String>()
        var seen = 0
        for (f in model.files) {
            val file = File(dir(model), f.name)
            if (!file.isFile) continue
            seen++
            // Always hashed (never from the memory above): this is the explicit check, e.g. before a model is loaded.
            if (file.length() != f.bytes || !hash(file).equals(f.sha256, ignoreCase = true)) {
                trusted.remove(file.path)
                file.delete()
                damaged += f.name
            } else {
                trusted["${file.path}"] = "${file.length()}:${file.lastModified()}"
            }
        }
        return when {
            damaged.isNotEmpty() -> Verdict.Damaged(damaged)
            seen == 0 -> Verdict.Absent
            else -> Verdict.Verified
        }
    }

    /** Deletes the unfinished downloads of [model] and leaves the files in place. */
    fun clearPartials(model: CatalogModel) {
        dir(model).listFiles().orEmpty()
            .filter { it.name.endsWith(ModelDownloader.PART) || it.name.endsWith(ModelDownloader.PART_RECORD) }
            .forEach { it.delete() }
    }

    /** Deletes [model]'s folder; returns the bytes freed. */
    fun delete(model: CatalogModel): Long {
        val freed = bytesOnDisk(model)
        dir(model).deleteRecursively()
        // models/ itself goes when the last model in it does.
        File(root, MODELS_ROOT).takeIf { it.isDirectory && it.list().isNullOrEmpty() }?.delete()
        return freed
    }

    /** Deletes every catalogue model (nothing else in the app's storage); returns the bytes freed. */
    fun deleteAll(): Long = models.sumOf(::delete)

    companion object {
        const val MODELS_ROOT = "models"
        const val CONSENT_FILE = "model-consent.json"
    }
}

/**
 * The seam for features that bundle their model today and download it after the integrator switches them: a file the user
 * downloaded wins, else the bundled copy from `assets/models/` (given as [bundled], which reads an asset by name or null).
 * To move a feature over: drop its asset, give it `ModelCatalog.<MODEL>` and read its bytes through this class, or through
 * `ModelStore.file` for a path to hand to ONNX Runtime. Its screen asks `ModelRuntime` to download when [available] is false.
 */
class BundledOrDownloaded(private val store: ModelStore, private val bundled: (String) -> ByteArray?) {
    fun bytes(model: CatalogModel, name: String): ByteArray? = store.file(model, name)?.readBytes() ?: bundled(name)

    /** True when every file of [model] is downloaded or bundled. */
    fun available(model: CatalogModel): Boolean = model.files.all { store.file(model, it.name) != null || bundled(it.name) != null }
}
