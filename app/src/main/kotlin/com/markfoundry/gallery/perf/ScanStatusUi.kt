package com.markfoundry.gallery.perf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The one line under a scan's Settings entry ("Paused: phone is warm", "Waiting: Smart search is scanning"), or null while
 * it runs at full speed or is not running. [job] is the scan's name ([ScanJob.name]).
 */
@Composable
fun rememberScanStatusLine(job: String): String? = rememberScanCondition(job)?.let(ScanStatusText::line)

/** What [job] is doing, for a page that words it its own way (the Backup card adds what the user can do about a pause). */
@Composable
fun rememberScanCondition(job: String): ScanCondition? {
    if (!Perf.isReady) return null
    val all by Perf.status.conditions.collectAsStateWithLifecycle()
    return all[job]
}

/** Whether [job] waited for another scan or was stopped by a Vault import: its status line says why its queued retry is not running yet. */
@Composable
fun rememberScanHeldBack(job: String): Boolean {
    if (!Perf.isReady) return false
    val all by Perf.status.conditions.collectAsStateWithLifecycle()
    return ScanStatusText.heldBack(all[job])
}
