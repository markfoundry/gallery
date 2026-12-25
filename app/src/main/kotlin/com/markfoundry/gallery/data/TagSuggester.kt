package com.markfoundry.gallery.data

import android.content.Context
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.domain.LabelCache
import com.markfoundry.gallery.domain.LabelVector
import com.markfoundry.gallery.domain.Suggested
import com.markfoundry.gallery.domain.TagSuggestions
import com.markfoundry.gallery.domain.TagVocabulary
import com.markfoundry.gallery.ml.smart.SmartModelFiles
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.ml.smart.SmartVectors
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/**
 * Suggested tags for one photo (docs/TAGS.md). Only when Smart search is on, its model files are in and the photo already
 * has a vector in the index: the photo's stored vector is compared with the vocabulary's ([TagVocabulary]), made once with
 * the CLIP text model and cached in a small file in no_backup (never backed up). No image is read or run through a model.
 *
 * The vocabulary is made by an app-scoped job ([SharedBuild]), not by the Info sheet that first asks: closing the sheet
 * only stops that sheet waiting, the job finishes and the result is kept, so the model work is never done twice.
 */
class TagSuggester private constructor(private val runtime: SmartRuntime, private val cache: File) {
    private val vocabulary = SharedBuild(CoroutineScope(SupervisorJob() + Dispatchers.Default)) { load() }

    /**
     * The labels worth offering for photo [photoId], best first; [have] are the lower-cased names it already has. Null
     * when none can be made now (Smart search off, models not installed, the photo not indexed yet): the screen then
     * shows no suggestions at all.
     */
    suspend fun suggest(photoId: Long, have: Set<String>): List<Suggested>? {
        if (!runtime.enabled || !runtime.readyNow) return null
        val photo = withContext(Dispatchers.IO) { runtime.vectorOf(photoId) } ?: return null
        val labels = vocabulary.get() ?: return null
        return withContext(Dispatchers.Default) { TagSuggestions.rank(photo, labels, have) }
    }

    private suspend fun load(): List<LabelVector>? = withContext(Dispatchers.IO) {
        val modelId = SmartModelFiles.MODEL_ID + SmartModelFiles.TEXT.sha256
        val dim = SmartVectors.DIM
        cache.takeIf { it.isFile }?.let { f ->
            LabelCache.decode(runCatching { f.readBytes() }.getOrDefault(ByteArray(0)), modelId, TagVocabulary.VERSION, dim)?.let { return@withContext it }
        }
        val vectors = runtime.embedTexts(TagVocabulary.LABELS.map { it.phrase }) ?: return@withContext null
        val made = TagVocabulary.LABELS.zip(vectors).mapNotNull { (l, v) -> v?.let { LabelVector(l.name, it) } }
        if (made.size != TagVocabulary.LABELS.size) return@withContext null
        runCatching {
            val tmp = File(cache.path + ".tmp")
            tmp.writeBytes(LabelCache.encode(modelId, TagVocabulary.VERSION, dim, made))
            if (!tmp.renameTo(cache)) tmp.delete()
        }.onFailure { Log.w(TAG, "load: the vocabulary vectors could not be cached", it) }
        made
    }

    companion object {
        private const val TAG = "TagSuggester"
        const val FILE_NAME = "tag-labels.bin"

        @Volatile private var instance: TagSuggester? = null

        fun get(context: Context): TagSuggester = instance ?: synchronized(this) {
            instance ?: TagSuggester(SmartRuntime.get(context), File(context.applicationContext.noBackupFilesDir, FILE_NAME)).also { instance = it }
        }
    }
}
