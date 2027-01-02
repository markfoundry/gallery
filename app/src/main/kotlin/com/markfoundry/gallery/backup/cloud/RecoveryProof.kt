package com.markfoundry.gallery.backup.cloud

import android.content.Context
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.engine.CodeVerdict
import com.markfoundry.sealedbucket.backup.cloud.engine.KeptCode
import com.markfoundry.sealedbucket.backup.cloud.engine.checkCode
import com.markfoundry.sealedbucket.backup.cloud.engine.keptCode

/**
 * The only ways a screen opens the sealed recovery code: to check a typed copy ([check]) or to show it ([read]). Both are the engine's, which compares in
 * constant time and never hands out the master key. Read at that moment, never kept, logged or written. Both read the file: off the main thread.
 */
internal object SavedCode {
    /**
     * Whether what was typed shows a copy of the code: its last four characters or all of it. [place] is the destination the page is for
     * ([com.markfoundry.gallery.domain.CloudConfig.target]): keys made for another one are not what the page is about. A file an earlier build wrote names no
     * destination at all, and its code is checked all the same: the check proves a copy and opens nothing.
     */
    fun check(repository: Repository, typed: String, place: String): CodeVerdict = repository.checkCode(typed, place)

    fun check(context: Context, typed: String, place: String): CodeVerdict = check(CloudSession.phoneRepository(context), typed, place)

    /** The code, to be shown. The caller wipes it when its screen goes. */
    fun read(context: Context): KeptCode = CloudSession.phoneRepository(context).keptCode()
}
