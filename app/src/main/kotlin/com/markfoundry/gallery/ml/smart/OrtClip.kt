package com.markfoundry.gallery.ml.smart

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.perf.OrtTuning
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * One CLIP half on ONNX Runtime (CPU unless [xnnpack]). The session is opened from the file's path, so ONNX Runtime
 * reads the model itself instead of the app holding a second copy on the Java heap. The only Smart search class that
 * touches ONNX. Any runtime error becomes a [ModelLoadException].
 */
class OrtClipSession private constructor(private val env: OrtEnvironment, private val session: OrtSession) : AutoCloseable {
    val inputName: String = session.inputNames.first()

    /** `image_embeds` or `text_embeds` (checked in the files, docs/SMART-SEARCH.md); else the first output. */
    val outputName: String = session.outputNames.firstOrNull { it.endsWith("_embeds") } ?: session.outputNames.first()

    /** Names, shapes and types as the file declares them, for the debug harness and the logs. */
    fun describe(): String {
        fun info(m: Map<String, ai.onnxruntime.NodeInfo>) = m.entries.joinToString { (k, v) ->
            val t = v.info as? TensorInfo
            "$k ${t?.type} ${t?.shape?.joinToString(",", "[", "]")}"
        }
        return "inputs: ${info(session.inputInfo)}; outputs: ${info(session.outputInfo)}"
    }

    /** The input as a direct buffer of its own, reused by every run: ONNX Runtime reads it in place. */
    private var input: FloatBuffer? = null

    fun runFloat(data: FloatArray, shape: LongArray): FloatArray {
        val count = shape.fold(1L) { a, b -> a * b }.toInt()
        val buf = input?.takeIf { it.capacity() >= count } ?: OrtTuning.directFloats(count).also { input = it }
        buf.clear()
        buf.put(data, 0, count)
        buf.flip()
        return run { OnnxTensor.createTensor(env, buf, shape) }
    }

    fun runLong(data: LongArray, shape: LongArray): FloatArray =
        run { OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape) }

    private fun run(make: () -> OnnxTensor): FloatArray {
        try {
            make().use { input ->
                session.run(mapOf(inputName to input), setOf(outputName)).use { result ->
                    val out = result.get(outputName).orElse(null) as? OnnxTensor ?: throw ModelLoadException("ONNX: no $outputName")
                    val buf = out.floatBuffer ?: throw ModelLoadException("ONNX: $outputName is not float")
                    return FloatArray(buf.remaining()).also { buf.get(it) }
                }
            }
        } catch (e: OrtException) {
            throw ModelLoadException("ONNX: ${e.message}", e)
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
        /** Execution providers this ONNX Runtime build has ("CPU", "XNNPACK", "NNAPI", ...). */
        fun providers(): Set<String> = try {
            OrtEnvironment.getAvailableProviders().map { it.name }.toSet()
        } catch (_: LinkageError) {
            emptySet()
        }

        fun open(file: File, threads: Int, xnnpack: Boolean = false): OrtClipSession {
            try {
                val env = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { opts ->
                    OrtTuning.configure(opts, threads)
                    if (xnnpack) opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                    env.createSession(file.path, opts)
                }
                return OrtClipSession(env, session)
            } catch (e: OrtException) {
                throw ModelLoadException("ONNX: could not load ${file.name}: ${e.message}", e)
            } catch (e: LinkageError) {
                throw ModelLoadException("ONNX: the runtime is not available on this phone", e)
            }
        }
    }
}

class OrtImageModel(private val s: OrtClipSession) : ImageModel {
    override fun embed(pixels: FloatArray, n: Int): FloatArray =
        s.runFloat(pixels, longArrayOf(n.toLong(), 3, ClipPreprocess.SIZE.toLong(), ClipPreprocess.SIZE.toLong()))

    override fun close() = s.close()
}

class OrtTextModel(private val s: OrtClipSession) : TextModel {
    override fun embed(ids: LongArray, n: Int): FloatArray = s.runLong(ids, longArrayOf(n.toLong(), ClipTokenizer.CONTEXT.toLong()))

    override fun close() = s.close()
}
