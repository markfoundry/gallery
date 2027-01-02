package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.cloud.share.ServiceRegistrar
import com.markfoundry.sealedbucket.backup.cloud.share.ShareEngineKit
import org.junit.Rule
import org.junit.rules.TemporaryFolder

/** [ShareSheetModelTest] with the share service the engine's, as on the phone. */
class ShareSheetModelRustTest : ShareSheetModelTest() {
    @get:Rule val tmp = TemporaryFolder()
    override val agent = ShareEngineKit.AGENT
    private val kit by lazy { ShareEngineKit(tmp.newFolder(), FakeDeviceKey(), service.port).also { it.save(owner) } }

    override fun registrar(): ServiceRegistrar = kit.service()
}
