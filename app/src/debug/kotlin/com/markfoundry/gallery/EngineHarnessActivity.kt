package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.markfoundry.gallery.backup.cloud.CoreLog
import com.markfoundry.gallery.backup.cloud.engine.EngineHarnessKit
import com.markfoundry.gallery.log.Log
import java.io.File
import kotlin.concurrent.thread

/**
 * The Rust engine on this device (docs/RUST_WIRING.md section 7), for adb only (it needs DUMP): in a fresh process, the library's first
 * use, then a setup and a backup of one file to a bucket in memory (no network) through the package's real ports, the cost of a
 * callback, and a port that throws. Logs counts, kinds and times under the tag `EngineHarness`, then deletes its folder.
 */
class EngineHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dir = File(applicationContext.filesDir, "engine-harness")
        thread(name = "engine-harness") {
            try {
                Log.i(TAG, "start, pid ${android.os.Process.myPid()}")
                for (line in EngineHarnessKit.firstUse()) Log.i(TAG, line)
                for (line in EngineHarnessKit.roundtrip(File(dir, "roundtrip"), CoreLog.None)) Log.i(TAG, line)
                for (line in EngineHarnessKit.throwingPort(File(dir, "throwing"), CoreLog.None)) Log.i(TAG, line)
                Log.i(TAG, "end")
            } catch (e: Throwable) {
                Log.e(TAG, "threw", e)
            } finally {
                dir.deleteRecursively()
            }
            runOnUiThread { finish() }
        }
    }

    private companion object {
        const val TAG = "EngineHarness"
    }
}
