package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.cloud.library.CachePolicy
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneSide
import com.markfoundry.sealedbucket.domain.BackupSource

/**
 * What a library visit and a restore need of the device besides [Host]: the network now, the phone's media library, the backup ledger, the address a
 * phone's file opens at, the private-folder rule and the saved copies' cap. Ports, never a platform type; each is read again when it is needed.
 */
class LibraryHost(
    /** How the phone is connected now, read when asked: no callback, no polling. */
    val link: () -> Link,
    /** The phone's media library (the "on this phone" marks, the phone's own copy, a restore's files), made when a session first asks. */
    val phone: () -> PhoneSide,
    /** What was backed up from this phone: the cheapest "already on this phone" tier reads a destination's rows of it. */
    val ledger: BackupLedger,
    /** The address a screen opens a phone's file at (the phone's own copy before the bucket's). */
    val uriOf: (BackupSource) -> String,
    /** Whether a folder (a relative path such as `DCIM/Camera/`) is private now: its tiles are blurred. */
    val privateFolder: (String) -> Boolean = { false },
    /** The owner's cap on the saved copies of what was opened, read again at every write and sweep, so a new choice holds from the next one. */
    val savedCap: () -> Long = { CachePolicy.DEFAULT_CAP },
)
