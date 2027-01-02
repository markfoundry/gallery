package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ShareEngineKit

/** [ShareLinksModelTest] with the share service the engine's, as on the phone. */
class ShareLinksModelRustTest : ShareLinksModelTest() {
    override val agent = ShareEngineKit.AGENT
    private val kit by lazy { ShareEngineKit(tmp.newFolder(), FakeDeviceKey(), service.port).also { it.save(owner) } }

    override fun registrar(): ServiceRegistrar = kit.service()
}
