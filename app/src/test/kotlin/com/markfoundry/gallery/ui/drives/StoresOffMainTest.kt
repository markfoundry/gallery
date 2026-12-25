package com.markfoundry.gallery.ui.drives

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first call of `BackupStores.config`, `DriveStores.grants` or `BackupStores.ledger` reads a file (the ledger opens a
 * database). A screen asks for them through `rememberOpenedStore` or inside `Dispatchers.IO`, never while it draws.
 */
class StoresOffMainTest {
    private val ui = File("src/main/kotlin/com/markfoundry/gallery/ui")
    private val direct = Regex("""(BackupStores\.(config|ledger)|DriveStores\.grants)\(""")

    @Test
    fun noScreenReadsAStoreFileOnTheMainThread() {
        assertTrue("run from the app module: ${ui.absolutePath}", ui.isDirectory)
        val bad = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            val lines = f.readLines()
            lines.withIndex().filter { (i, line) ->
                val code = line.substringBefore("//")
                direct.containsMatchIn(code) && lines.subList(maxOf(0, i - 8), i + 1).none { "Dispatchers.IO" in it || "Dispatchers.Default" in it }
            }.map { "${f.name}:${it.index + 1}" }
        }.toList()
        assertTrue("these read a store on the main thread: $bad", bad.isEmpty())
    }
}
