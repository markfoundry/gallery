package com.markfoundry.gallery.perf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The one line under a scan's Settings entry ("Paused: phone is warm", "Waiting: Smart search is scanning"), or null while
 * it runs at full speed or is not running. [job] is the scan's name ([ScanJob.name]).
 */
@Composable
fun rememberScanStatusLine(job: String): String? {
    if (!Perf.isReady) return null
    val all by Perf.status.conditions.collectAsStateWithLifecycle()
    return all[job]?.let(ScanStatusText::line)
}

/** Whether [job] is paused or waits for another scan: its status line says why, and a queued retry is not waiting for the charger. */
@Composable
fun rememberScanHeldBack(job: String): Boolean {
    if (!Perf.isReady) return false
    val all by Perf.status.conditions.collectAsStateWithLifecycle()
    return ScanStatusText.heldBack(all[job])
}
