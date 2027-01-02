package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.markfoundry.gallery.cloudlib.DrillHarness
import com.markfoundry.gallery.log.Log
import kotlin.concurrent.thread

/**
 * The rebuild drill's switches (docs/REBUILD_DRILL.md), for adb only (it needs DUMP): `arm` (`port` of the fake bucket on the computer, 0 to
 * end the drill), `setup` (`bucket`, `region`, `keyId`, `secret`, and `code` when the backup is already there), `backup` ("Back up now"),
 * `library` (the cloud library's read of the list), `restore` (a thumbnail and a photo opened, then everything the library shows
 * restored by the real worker), `forget` (Stop using), `userdata` (a tag, a date, an album, a hidden album, a blurred folder), `dropkey` (the phone's own key for
 * the secrets file is deleted, the file left) and `report` (counts and sizes only).
 */
class DrillHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val probe = intent.getStringExtra("probe") ?: "report"
        val app = applicationContext
        thread(name = "drill-harness") {
            try {
                Log.i(TAG, "probe $probe: start, pid ${android.os.Process.myPid()}")
                when (probe) {
                    "arm" -> DrillHarness.arm(app, intent.getIntExtra("port", 0))
                    "setup" -> DrillHarness.setup(
                        app,
                        bucket = intent.getStringExtra("bucket").orEmpty(),
                        region = intent.getStringExtra("region").orEmpty(),
                        keyId = intent.getStringExtra("keyId").orEmpty(),
                        secret = intent.getStringExtra("secret").orEmpty(),
                        code = intent.getStringExtra("code"),
                    )
                    "backup" -> DrillHarness.backup(app)
                    "library" -> DrillHarness.library(app)
                    "restore" -> DrillHarness.restore(app)
                    "forget" -> DrillHarness.forget(app)
                    "userdata" -> DrillHarness.userData(app)
                    "dropkey" -> DrillHarness.dropDeviceKey(app)
                    "report" -> DrillHarness.report(app)
                    else -> Log.w(TAG, "probe $probe: unknown")
                }
                Log.i(TAG, "probe $probe: end")
            } catch (e: Throwable) {
                Log.e(TAG, "probe $probe: threw", e)
            }
            runOnUiThread { finish() }
        }
    }

    private companion object {
        const val TAG = "DrillHarness"
    }
}
