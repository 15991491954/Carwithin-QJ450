package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaFtpPeerPolicyTest {
    @Test
    fun acceptsOnlyConfiguredPeerForControlAndPassiveDataSockets() {
        assertTrue(OtaFtpServer.isAllowedPeer("192.168.1.100", "192.168.1.100"))
        assertFalse(OtaFtpServer.isAllowedPeer("192.168.1.100", "192.168.1.50"))
    }

    @Test
    fun nullAllowlistPreservesStandaloneTestServerBehavior() {
        assertTrue(OtaFtpServer.isAllowedPeer(null, "127.0.0.1"))
    }
}
