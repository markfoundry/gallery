package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.IOException
import java.util.Locale

/**
 * Whether a ledger record's copy is still on the drive with the size it had: each folder is listed once, however many
 * records it holds. A listing that fails for a reason of its own says "there" (a copy is never made twice on a doubt); a
 * drive that is gone, or full, is told on ([TargetUnavailable], [TargetFull]).
 */
class DrivePresence(private val target: BackupTarget) {
    private val listings = HashMap<String, Map<String, Long>?>()

    fun isThere(r: BackupRecord): Boolean {
        val parts = r.destPath.split('/')
        val folders = parts.dropLast(1)
        val key = folders.joinToString("/").lowercase(Locale.ROOT)
        if (key !in listings) {
            listings[key] = try {
                target.list(folders).filterNot { it.isDir }.associate { it.name.lowercase(Locale.ROOT) to it.sizeBytes }
            } catch (e: TargetUnavailable) {
                throw e
            } catch (e: TargetFull) {
                throw e
            } catch (e: IOException) {
                null
            }
        }
        val seen = listings.getValue(key)
        // A drive that does not say a size (a negative one) is believed.
        return seen == null || seen[parts.last().lowercase(Locale.ROOT)]?.let { it < 0 || it == r.sizeBytes } == true
    }
}
