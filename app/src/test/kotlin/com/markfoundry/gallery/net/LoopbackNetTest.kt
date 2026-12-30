package com.markfoundry.gallery.net

import com.markfoundry.sealedbucket.net.LoopbackNet
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackNetTest {
    @Test
    fun theAppsTestsReadTheTransportModulesFixtures() {
        val from = LoopbackNet::class.java.protectionDomain.codeSource.location.path
        assertTrue(from, from.contains("/sealed-bucket/kotlin/transport-jdk/build/"))
    }
}
