package com.markfoundry.sealedbucket.backup.cloud

import java.util.concurrent.CopyOnWriteArrayList

/** A [CoreLog] that keeps what it is given, for the tests that read what a class logs: each message, at any level. */
class RecordingLog : CoreLog {
    val lines = CopyOnWriteArrayList<String>()

    override fun d(tag: String, message: String) {
        lines += message
    }

    override fun i(tag: String, message: String) {
        lines += message
    }

    override fun w(tag: String, message: String) {
        lines += message
    }
}
