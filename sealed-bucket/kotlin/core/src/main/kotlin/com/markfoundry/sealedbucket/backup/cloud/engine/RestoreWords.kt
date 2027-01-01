package com.markfoundry.sealedbucket.backup.cloud.engine

import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.sealedbucket.ffi.RestoreWhy as EngineRestoreWhy

/**
 * Why a restore's item did not land, the engine's value in the package's own enum (for `RestoreState.failed`, docs/RUST_WIRING.md W3).
 * Every value is named and there is no `else`: one the engine gains does not compile here until it has its word, so none is ever shown
 * as another (a file deleted from the backup on purpose is not "missing" and not "not written").
 */
internal fun EngineRestoreWhy.worded(): RestoreWhy = when (this) {
    EngineRestoreWhy.DAMAGED -> RestoreWhy.DAMAGED
    EngineRestoreWhy.MISSING -> RestoreWhy.MISSING
    EngineRestoreWhy.DELETED_FROM_BACKUP -> RestoreWhy.DELETED_FROM_BACKUP
    EngineRestoreWhy.NOT_WRITTEN -> RestoreWhy.NOT_WRITTEN
}
