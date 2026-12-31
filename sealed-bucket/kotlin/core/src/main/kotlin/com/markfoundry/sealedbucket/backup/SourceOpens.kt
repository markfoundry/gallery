package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.io.InputStream

/** How a run opens a file of the phone: a file that cannot be opened is one failed file, never the end of the run. */
internal object SourceOpens {
    /**
     * [source] opened, or null when the phone cannot give it. A media provider answers some rows with an exception that is no IOException
     * (the restore's matching meets the same, `LocalMatch`): those are caught by name, so the file counts as failed and the files behind it
     * are still copied. Anything else is a fault of the run itself and is left to end it.
     */
    fun orNull(reader: SourceReader, source: BackupSource): InputStream? = try {
        reader.open(source)
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    } catch (e: IllegalStateException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: UnsupportedOperationException) {
        null
    } catch (e: NullPointerException) {
        null
    }
}
