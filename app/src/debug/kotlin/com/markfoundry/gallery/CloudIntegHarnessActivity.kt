package com.markfoundry.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.markfoundry.gallery.cloudgrid.CloudGridPerf
import com.markfoundry.gallery.cloudlib.IntegHarness
import com.markfoundry.gallery.log.Log
import kotlin.concurrent.thread

/**
 * The integration harness's switches (docs/CLOUD_BACKUP.md 13.6), for adb only (it needs DUMP): `seed` (a bucket sealed on the phone and a
 * destination set up for it; then the app opens on its Back up page through the real screens), `slow` (milliseconds before each read of an
 * original), `down` (every request fails as an unreachable bucket's, `on` false to end it), `blur` (the harness folder marked blurred on the phone, `on` false to unmark), `report` (counts only) and `clean` (every file and
 * row the harness made, its destination forgotten, its folder unmarked).
 */
class CloudIntegHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val probe = intent.getStringExtra("probe") ?: "report"
        val app = applicationContext
        thread(name = "integ-harness") {
            try {
                Log.i(TAG, "probe $probe: start, pid ${android.os.Process.myPid()}")
                when (probe) {
                    "seed" -> IntegHarness.seed(app, intent.getIntExtra("photos", 60), freeUp = intent.getBooleanExtra("freeup", false))
                    // docs/CLOUD_GRID.md, "Speed": the harness bucket's photos as photos this phone moved, with their previews kept.
                    "moved" -> CloudGridPerf.seed(app, intent.getIntExtra("photos", 60), intent.getLongExtra("first", 0L), intent.getLongExtra("last", 0L), intent.getBooleanExtra("previews", true))
                    "slow" -> IntegHarness.slow(app, intent.getLongExtra("ms", 0L))
                    "down" -> IntegHarness.down(app, intent.getBooleanExtra("on", true))
                    "blur" -> IntegHarness.blur(app, IntegHarness.FOLDER, intent.getBooleanExtra("on", true))
                    "report" -> IntegHarness.report(app)
                    "clean" -> {
                        CloudGridPerf.clean(app)
                        IntegHarness.clean(app)
                    }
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
        const val TAG = "IntegHarness"
    }
}
