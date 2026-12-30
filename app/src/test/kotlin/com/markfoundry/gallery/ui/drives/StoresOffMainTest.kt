package com.markfoundry.gallery.ui.drives

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first call of `BackupStores.config`, `DriveStores.grants` or `BackupStores.ledger` reads a file (the ledger opens a
 * database). A screen asks for them through `rememberOpenedStore(Stores::name)` or inside a block that runs on
 * `Dispatchers.IO`, never while it draws. The check looks at each call's own enclosing blocks, not at the lines near it.
 * The same holds for a call that crosses into the Rust layer: its first one loads the native library and runs its self-test.
 */
class StoresOffMainTest {
    private val call = Regex("""(BackupStores\.(config|ledger)|DriveStores\.grants)\(""")
    private val reference = Regex("""(BackupStores|DriveStores)::\w+""")

    /** What reaches the Rust layer from a screen. `CloudCode.text`, `groups` and the typing helpers are Kotlin and may be read while drawing. */
    private val rust = Regex(
        """CloudCode\.(parse|generate)\(|CloudKeys\(|Cloud(Seal|Repo)\.|SigV4\.|ShareSeal\.|Rust(Format|Code|Signer|Share)\.|\.newKeys\(|\.(formatUsable|canForgetKeys)\(|secrets\([^)]*\)\.load\(|flow\.(look|newCode|finishNew|finishExisting)\(""",
    )

    /**
     * The one crossing a screen makes on the main thread: the new code's secret, drawn right after `CloudSetupFlow.look`'s probe, whose signed
     * requests passed the gate on `Dispatchers.IO`. It is never the first call, so it neither loads the library nor meets a failed self-test.
     */
    private val afterTheGate = setOf("ui/backup/CloudSetupPage.kt" to "flow.newCode(")

    /** The calls of [call] in [text] that are not inside a block whose header names a background dispatcher: "line: call". */
    private fun onMain(text: String, call: Regex = this.call): List<String> = call.findAll(text).filterNot { m -> enclosingHeaders(text, m.range.first).any { "Dispatchers.IO" in it || "Dispatchers.Default" in it } }
        .map { "${text.substring(0, it.range.first).count { c -> c == '\n' } + 1}: ${it.value}" }.toList()

    /** The statement before each `{` that is still open at [at], outermost first: what opens the block. */
    private fun enclosingHeaders(text: String, at: Int): List<String> {
        val open = ArrayList<Int>()
        for (i in 0 until at) {
            when (text[i]) {
                '{' -> open += i
                '}' -> if (open.isNotEmpty()) open.removeAt(open.lastIndex)
            }
        }
        return open.map { text.substring(text.lastIndexOfAny(charArrayOf('{', '}', ';'), it - 1) + 1, it) }
    }

    @Test
    fun noScreenReadsAStoreFileOnTheMainThread() {
        val bad = SourceScan.files().filter { it.first.startsWith("ui/") }.flatMap { (rel, f) -> onMain(SourceScan.code(f)).map { "$rel:$it" } }
        assertTrue("these read a store on the main thread: $bad", bad.isEmpty())
    }

    @Test
    fun noScreenCallsTheRustLayerOnTheMainThread() {
        val bad = SourceScan.files().filter { it.first.startsWith("ui/") }.flatMap { (rel, f) ->
            onMain(SourceScan.code(f), rust).filterNot { hit -> afterTheGate.any { (file, what) -> rel == file && hit.endsWith(what) } }.map { "$rel:$it" }
        }
        assertTrue("these call the Rust layer on the main thread: $bad", bad.isEmpty())
    }

    @Test
    fun aStoreIsOnlyEverHandedToRememberOpenedStoreByName() {
        val bad = SourceScan.files().filter { it.first.startsWith("ui/") }.flatMap { (rel, f) ->
            val text = SourceScan.code(f)
            reference.findAll(text).filterNot { text.substring(maxOf(0, it.range.first - "rememberOpenedStore(".length), it.range.first) == "rememberOpenedStore(" }
                .map { "$rel:${it.value}" }.toList()
        }
        assertTrue("a store reference outside rememberOpenedStore: $bad", bad.isEmpty())
    }

    @Test
    fun theCheckSeesACallOnTheMainThreadAndOneOnTheIoDispatcher() {
        val main = """
            @Composable
            fun Screen() {
                val context = LocalContext.current
                val store = remember { DriveStores.grants(context) }
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { BackupStores.ledger(context) } }
            }
        """.trimIndent()
        assertEquals(1, onMain(main).size)
        assertTrue(onMain(main).single().endsWith("DriveStores.grants("))
        // A dispatcher named only near the call, in another block, does not count.
        val near = """
            fun a() { withContext(Dispatchers.IO) { x() } }
            fun b() { BackupStores.config(context) }
        """.trimIndent()
        assertEquals(1, onMain(near).size)
        val nested = "suspend fun c() = withContext(Dispatchers.IO) { if (x) { DriveStores.grants(context).update { it } } }"
        assertTrue(onMain(nested).isEmpty())
        val code = "fun d() { Text(code.text); val p = CloudCode.parse(typed); scope.launch { withContext(Dispatchers.IO) { flow.finishExisting(look, typed) } } }"
        assertEquals(listOf("1: CloudCode.parse("), onMain(code, rust))
    }
}
