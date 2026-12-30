package com.markfoundry.sealedbucket.backup

/**
 * Why the host paused a run ([BackupControl.pausedFor]), as far as the uploads in flight go. Either way no file starts after it.
 * [LET_UPLOADS_FINISH]: the ones in flight finish (cut, a long video would start again from its first byte next run). [END_UPLOADS]: they
 * are ended, as a stop ends them.
 */
enum class PauseKind { LET_UPLOADS_FINISH, END_UPLOADS }
