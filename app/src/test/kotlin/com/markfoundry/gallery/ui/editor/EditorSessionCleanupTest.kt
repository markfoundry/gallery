package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSessionCleanupTest {
    @Test
    fun aReplaceThatIsCancelledStillDeletesItsRenderFolderAndClearsSaving() {
        // The finally of EditorSession.replace: withContext(IO) throws when the coroutine was cancelled (the screen went away), so the
        // folder would stay and `saving` would not be cleared.
        val text = SourceScan.code(File(SourceScan.main, "ui/editor/EditorSession.kt"))
        val fn = text.substring(text.indexOf("fun replace("))
        val fin = fn.substring(fn.indexOf("} finally {"), fn.indexOf("fun restore("))
        assertTrue(fin.contains("withContext(NonCancellable + Dispatchers.IO)"))
        assertTrue(fin.indexOf("deleteRecursively") < fin.indexOf("saving = null"))
    }
}
