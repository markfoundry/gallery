package com.markfoundry.gallery

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.markfoundry.sealedbucket.oracle.diff.Bindings
import com.markfoundry.sealedbucket.oracle.diff.Differential
import java.io.File
import kotlin.concurrent.thread

/**
 * Debug-only: the Rust-against-oracle differential on the device, through the Android libgcb_ffi.so (tmp/rust-wiring-plan.md section 4.3,
 * gate 6). Kept here, outside every source set, until the app can build it; then it moves to app/src/debug/kotlin/com/markfoundry/gallery/
 * unchanged. It needs, in the app's build file: `debugImplementation(project(":cloudcore-oracle"))`, the generated bindings on the debug
 * runtime path (:cloudcore takes :cloudcore-rust), and JNA's Android library in the app (decision D1). In app/src/debug/AndroidManifest.xml:
 *
 *     <activity android:name=".RustDiffHarnessActivity" android:exported="true" android:permission="android.permission.DUMP"
 *         android:theme="@style/Theme.Gallery" />
 *
 * Run on the emulator: `adb shell am start -n com.markfoundry.gallery/.RustDiffHarnessActivity --es seeds 1,2,3 --ei cases 300`. The report
 * goes to the app's files folder (`adb shell run-as com.markfoundry.gallery cat files/rust-diff.txt`), one line of counts to logcat (RustDiff).
 */
class RustDiffHarnessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val seeds = intent.getStringExtra("seeds")?.split(",")?.map { it.trim().toLong() } ?: listOf(1L, 2L, 3L)
        val cases = intent.getIntExtra("cases", 300)
        thread(name = "rust-diff") {
            val report = Differential(Bindings(), seeds, perKind = cases / 20, perFunction = cases).run()
            File(filesDir, "rust-diff.txt").writeText(report.summary())
            Log.i(TAG, "onCreate: ${report.total} cases, ${report.differences.size} differences, ${report.known.values.sum()} known, seeds ${seeds.joinToString(",")}")
            runOnUiThread { finish() }
        }
    }

    private companion object {
        const val TAG = "RustDiff"
    }
}
