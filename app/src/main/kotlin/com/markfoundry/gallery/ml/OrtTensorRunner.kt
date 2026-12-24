package com.markfoundry.gallery.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.FloatBuffer

/**
 * [TensorRunner] on ONNX Runtime (CPU). The only class that touches ONNX; everything around it is tested
 * on the JVM with fakes. Any runtime error becomes a [ModelLoadException], so a bad model stops the scan
 * with an error state instead of crashing the app.
 */
class OrtTensorRunner private constructor(private val env: OrtEnvironment, private val session: OrtSession) : TensorRunner {
    override val inputShapes: Map<String, LongArray> = shapes(session.inputInfo.mapValues { it.value.info })
    override val outputShapes: Map<String, LongArray> = shapes(session.outputInfo.mapValues { it.value.info })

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
        /** Loads a model from its bytes. Throws [ModelLoadException] for anything that is not a usable model. */
        fun create(model: ByteArray, threads: Int = 2): OrtTensorRunner {
            try {
                val env = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { opts ->
                    opts.setIntraOpNumThreads(threads)
                    opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    env.createSession(model, opts)
                }
                return OrtTensorRunner(env, session)
            } catch (e: OrtException) {
                throw ModelLoadException("ONNX: could not load the model: ${e.message}", e)
            } catch (e: LinkageError) {
                // UnsatisfiedLinkError the first time the native library is missing; NoClassDefFoundError on every
                // later call (OrtEnvironment's static setup failed once), which "Try again" would otherwise crash on.
                throw ModelLoadException("ONNX: the runtime is not available on this phone", e)
            }
        }

        private fun shapes(info: Map<String, Any?>): Map<String, LongArray> =
            info.mapValues { (it.value as? TensorInfo)?.shape ?: LongArray(0) }
    }
}
