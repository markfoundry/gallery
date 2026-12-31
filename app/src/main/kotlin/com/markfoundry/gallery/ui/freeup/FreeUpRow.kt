package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.FreeUpRules

/**
 * Whether the Back up page leads to Free up space: for a drive backup and a bucket, and not for a folder Free up space could never work
 * with, the phone's own storage and Android's own folders: that page could only refuse. Every other refusal (an unknown provider, no
 * access yet, a drive not plugged in, a bucket offline) has something the page can put right.
 */
object FreeUpRow {
    fun shown(config: BackupConfig): Boolean {
        if (config.isCloud) return true
        if (config.treeUri == null) return false
        val refusal = FreeUpRules.destinationOf(config).second
        return refusal != FreeUpRefusal.ON_THIS_PHONE && refusal != FreeUpRefusal.IN_ANDROID_FOLDER
    }
}
