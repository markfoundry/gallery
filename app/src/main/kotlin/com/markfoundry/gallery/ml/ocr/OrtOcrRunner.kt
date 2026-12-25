package com.markfoundry.gallery.ml.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.Tensor
import com.markfoundry.gallery.ml.TensorRunner
import java.nio.FloatBuffer

/**
 * One OCR model on ONNX Runtime (CPU), as a [TensorRunner]. The only OCR class that touches ONNX Runtime. Both models take
 * inputs of any size, so ORT's memory-pattern planning (which helps only for one fixed shape) and its CPU arena (which would
 * keep the largest run's memory for as long as the session lives) are off: the memory of a big photo goes back after each run.
 * Any runtime error becomes a [ModelLoadException].
 */
class OrtOcrRunner private constructor(private val env: OrtEnvironment, private val session: OrtSession) : TensorRunner {
    override val inputShapes: Map<String, LongArray> = shapes(session.inputInfo.mapValues { it.value.info })
    override val outputShapes: Map<String, LongArray> = shapes(session.outputInfo.mapValues { it.value.info })

    /** The model's own metadata (`character` for the recognizer). */
    val metadata: Map<String, String> = try {
        session.metadata.customMetadata
    } catch (_: OrtException) {
        emptyMap()
    }

    override fun run(inputs: Map<String, Tensor>): Map<String, Tensor> {
        val ort = LinkedHashMap<String, OnnxTensor>()
        try {
            for ((name, t) in inputs) ort[name] = OnnxTensor.createTensor(env, FloatBuffer.wrap(t.data), t.shape)
            session.run(ort).use { result ->
                val out = LinkedHashMap<String, Tensor>()
                for ((name, value) in result) {
                    val tensor = value as? OnnxTensor ?: throw ModelLoadException("ONNX: output $name is not a tensor")
                    val buffer = tensor.floatBuffer ?: throw ModelLoadException("ONNX: output $name is not float")
                    val data = FloatArray(buffer.remaining())
                    buffer.get(data)
                    out[name] = Tensor(tensor.info.shape, data)
                }
                return out
            }
        } catch (e: OrtException) {
            throw ModelLoadException("ONNX: ${e.message}", e)
        } finally {
            ort.values.forEach { it.close() }
        }
    }

    override fun close() {
        try {
            session.close()
        } catch (_: OrtException) {
            // Nothing useful to do when closing fails.
        }
    }

    companion object {
        fun create(model: ByteArray, threads: Int = OcrTuning.THREADS): OrtOcrRunner {
            try {
                val env = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { opts ->
                    opts.setIntraOpNumThreads(threads)
                    opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    opts.setMemoryPatternOptimization(false)
                    opts.setCPUArenaAllocator(false)
                    env.createSession(model, opts)
                }
                return OrtOcrRunner(env, session)
            } catch (e: OrtException) {
                throw ModelLoadException("ONNX: could not load the model: ${e.message}", e)
            } catch (e: LinkageError) {
                // UnsatisfiedLinkError the first time the native library is missing; NoClassDefFoundError on every later call.
                throw ModelLoadException("ONNX: the runtime is not available on this phone", e)
            }
        }

        private fun shapes(info: Map<String, Any?>): Map<String, LongArray> =
            info.mapValues { (it.value as? TensorInfo)?.shape ?: LongArray(0) }
    }
}
