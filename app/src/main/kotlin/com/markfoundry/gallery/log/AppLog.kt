package com.markfoundry.gallery.log

import com.markfoundry.sealedbucket.backup.cloud.CoreLog

/** The cloud code's log on the phone: each line goes to [Log] as it is, so it follows the same release rules and lands in the log file. */
object AppLog : CoreLog {
    override fun d(tag: String, message: String) {
        Log.d(tag, message)
    }

    override fun i(tag: String, message: String) {
        Log.i(tag, message)
    }

    override fun w(tag: String, message: String) {
        Log.w(tag, message)
    }
}
