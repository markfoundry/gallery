package com.markfoundry.gallery.ml

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.markfoundry.gallery.net.ConsentCheck
import com.markfoundry.gallery.net.DownloadResult
import com.markfoundry.gallery.net.HostPolicy
import com.markfoundry.gallery.net.JdkTransport
import com.markfoundry.gallery.net.ModelDownloader
import com.markfoundry.gallery.net.ModelGateway
import com.markfoundry.gallery.net.NetError
import com.markfoundry.gallery.net.RemoteFile
import java.io.File
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Debug builds only: runs the real downloader on the phone's own HTTP stack against a local fake server (the emulator's
 * host, 10.0.2.2, for which the debug network config allows plain http). It shows what unit tests on a JVM cannot: what
 * Android's HttpURLConnection really sends, and resume with Range and If-Range. Start it with
 * `adb shell am start -n com.markfoundry.gallery/.ml.ModelDownloadHarnessActivity --es base http://10.0.2.2:18765`
 * and read logcat tag `ModelDlHarness`. Never points at a real host.
 */
class ModelDownloadHarnessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = intent.getStringExtra("base") ?: "http://10.0.2.2:18765"
        thread(name = "model-dl-harness") {
            try {
                run(base)
            } catch (e: Throwable) {
                Log.e(TAG, "run: crashed", e)
            }
            finish()
        }
    }

    private fun run(base: String) {
        val size = 3 * 1024 * 1024
        val block = MessageDigest.getInstance("SHA-256").digest("photos-harness".toByteArray())
        val data = ByteArray(size) { block[it % block.size] }
        val sha = hex(MessageDigest.getInstance("SHA-256").digest(data))
        val dir = File(noBackupFilesDir, "harness-dl").apply { deleteRecursively(); mkdirs() }
        val policy = HostPolicy.forTests(setOf("http"), setOf("10.0.2.2"))
        val gateway = ModelGateway(policy, JdkTransport(allowCleartext = true), ConsentCheck { true })
        val downloader = ModelDownloader(gateway)
        val viaRedirect = RemoteFile("blob.bin", size.toLong(), sha, "$base/redirect")

        // A. Consent off: refused before any socket (the server log must show no request for this).
        val off = runCatching { ModelGateway(policy, JdkTransport(allowCleartext = true), ConsentCheck { false }).get("harness", "$base/blob.bin") }
        Log.i(TAG, "A consent off: ${off.exceptionOrNull()?.javaClass?.simpleName}")

        // B. The production gateway refuses plain http and an address that is not on the list, before any socket.
        val prod = ModelGateway(HostPolicy.production(), JdkTransport(), ConsentCheck { true })
        val refused = runCatching { prod.get("harness", "$base/blob.bin") }
        Log.i(TAG, "B production gateway on $base: ${refused.exceptionOrNull()?.javaClass?.simpleName} ${(refused.exceptionOrNull() as? NetError)?.message}")

        // C. First download: the server drops the connection after 1 MiB. The part must stay.
        val first = downloader.downloadFile("harness", viaRedirect, dir)
        val part = File(dir, "blob.bin.part")
        Log.i(TAG, "C first run: ${describe(first)}, part=${part.length()} bytes, final exists=${File(dir, "blob.bin").exists()}")

        // D. Second run: resumes with Range and If-Range, then the size and SHA-256 are checked.
        val second = downloader.downloadFile("harness", viaRedirect, dir)
        val final = File(dir, "blob.bin")
        Log.i(TAG, "D second run: ${describe(second)}, final=${final.length()} bytes, sha ok=${final.isFile && ModelDownloader.sha256(final) == sha}, part left=${part.exists()}")

        // E. A file of the right size with other bytes: refused and deleted.
        val wrong = downloader.downloadFile("harness", RemoteFile("wrong.bin", size.toLong(), sha, "$base/wrong.bin"), dir)
        Log.i(TAG, "E wrong content: ${describe(wrong)}, final exists=${File(dir, "wrong.bin").exists()}, part exists=${File(dir, "wrong.bin.part").exists()}")

        dir.deleteRecursively()
        Log.i(TAG, "done")
    }

    private fun describe(r: DownloadResult): String = if (r is DownloadResult.Failed) "Failed(${r.failure})" else "Done"

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "ModelDlHarness"
    }
}
