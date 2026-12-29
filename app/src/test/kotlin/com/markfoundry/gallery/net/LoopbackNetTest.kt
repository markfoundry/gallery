package com.markfoundry.gallery.net

import org.junit.Assert.assertTrue
import org.junit.Test

class LoopbackNetTest {
    @Test
    fun theAppsTestsReadTheTransportModulesFixtures() {
        val from = LoopbackNet::class.java.protectionDomain.codeSource.location.path
        assertTrue(from, from.contains("/cloudcore-jdk/build/"))
    }
}
