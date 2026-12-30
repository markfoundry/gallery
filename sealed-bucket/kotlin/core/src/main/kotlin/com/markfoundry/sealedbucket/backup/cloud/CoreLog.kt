package com.markfoundry.sealedbucket.backup.cloud

/**
 * Where the cloud code writes its log lines. The app passes its own log ([com.markfoundry.gallery.log.AppLog]), which drops debug lines in a
 * release build; a line says what happened with ids, counts and class names, never a key, a path or where the bucket is.
 */
interface CoreLog {
    fun d(tag: String, message: String)

    fun i(tag: String, message: String)

    fun w(tag: String, message: String)

    /** Writes nothing: what a class built without a log (a test's) gets. */
    object None : CoreLog {
        override fun d(tag: String, message: String) = Unit

        override fun i(tag: String, message: String) = Unit

        override fun w(tag: String, message: String) = Unit
    }
}
