package com.markfoundry.gallery.ml

import android.content.Context

/**
 * Models from `app/src/main/assets/models/` (see docs/models.md). They are not in the repository yet:
 * until the owner approves fetching them and their checksums are pinned in [ModelFiles], [status] is MISSING
 * (even if files are dropped in) and People shows "not installed". Assets cannot change while the app runs,
 * so the checks are done once per process.
 */
class AssetModelProvider(private val context: Context, private val rules: QualityRules = QualityRules()) : ModelProvider {
    private val checked: ModelStatus by lazy {
        ModelFiles.status(context.assets.list(ModelFiles.DIR)?.toSet().orEmpty(), ModelFiles.pins(), ::read)
    }

    private val sface: String by lazy { "sface:" + ModelFiles.sha256Hex(read(ModelFiles.RECOGNIZER)) }

    override fun status(): ModelStatus = try {
        checked
    } catch (_: Exception) {
        ModelStatus.BROKEN
    }

    override fun fingerprint(): String = sface

    override fun open(): FacePipeline {
        val detector = OrtTensorRunner.create(read(ModelFiles.DETECTOR))
        val recognizer = try {
            OrtTensorRunner.create(read(ModelFiles.RECOGNIZER))
        } catch (e: Exception) {
            detector.close()
            throw e
        }
        return try {
            FacePipeline(YuNetDetector(detector), SFaceEmbedder(recognizer), rules, fingerprint = fingerprint())
        } catch (e: Exception) {
            detector.close()
            recognizer.close()
            throw e
        }
    }

    private fun read(name: String): ByteArray = context.assets.open("${ModelFiles.DIR}/$name").use { it.readBytes() }
}
