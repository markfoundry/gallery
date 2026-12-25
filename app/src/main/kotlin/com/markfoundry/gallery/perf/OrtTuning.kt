package com.markfoundry.gallery.perf

import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * How every ONNX session in the app is set up so a scan stays a good citizen (docs/EFFICIENCY.md). None of this changes
 * what a model computes: the graph optimisation level stays `ALL_OPT`. Checked on the emulator: 336 vectors made by the
 * old setup (4 threads, arena and memory pattern on, spinning) and the same photos made by this one are byte for byte
 * identical in the index (a quantised int8 model, so the sums are exact; a float model has not been compared).
 *
 * - **Threads.** Background work (a scan nobody waits for) runs 2 intra-op threads and 1 inter-op thread in sequential
 *   mode; a search typed by the user may use [FOREGROUND_THREADS].
 * - **No spinning.** ONNX Runtime's pool threads busy-wait for the next run by default, burning a core between photos
 *   and fighting the duty cycle; they block instead.
 * - **No memory pattern, no arena.** The memory-pattern planner and the CPU arena keep every temporary of the biggest run
 *   alive for the life of the session; without them the temporaries go back to the allocator after each run. With the
 *   buffer reuse, Smart search's native heap went from 208 to 127 MB on the emulator (the share of each change was not
 *   measured one by one).
 */
object OrtTuning {
    const val BACKGROUND_THREADS = 2
    const val FOREGROUND_THREADS = 4

    /** Flip to true only if a measurement says the arena is worth its memory (docs/EFFICIENCY.md has the numbers). */
    const val CPU_ARENA = false

    @Throws(OrtException::class)
    fun configure(opts: OrtSession.SessionOptions, threads: Int) {
        opts.setIntraOpNumThreads(threads)
        opts.setInterOpNumThreads(1)
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setMemoryPatternOptimization(false)
        opts.setCPUArenaAllocator(CPU_ARENA)
        opts.addConfigEntry("session.intra_op.allow_spinning", "0")
        opts.addConfigEntry("session.inter_op.allow_spinning", "0")
    }

    /** A direct float buffer ([floats] long): ONNX Runtime reads it in place instead of copying a heap array each run. */
    fun directFloats(floats: Int): FloatBuffer = ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
}
