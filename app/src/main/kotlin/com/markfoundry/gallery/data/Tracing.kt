package com.markfoundry.gallery.data

import android.os.Trace

/**
 * A named section in system traces (atrace or Perfetto, see docs/PERFORMANCE.md) around work that is worth seeing
 * there: the library load, groupings, geometry. Costs one flag check when no trace is recording.
 */
inline fun <T> traced(name: String, block: () -> T): T {
    Trace.beginSection(name)
    try {
        return block()
    } finally {
        Trace.endSection()
    }
}
