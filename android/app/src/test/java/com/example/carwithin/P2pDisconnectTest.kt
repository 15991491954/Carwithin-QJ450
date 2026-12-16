package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2pDisconnectTest {
    @Test fun onlyReleaseOurOwnRequestForTheSameDashboard() {
        val dash = Target("qj5inch-test", "02:00:00:00:00:01")
        fun canRelease(request: Target? = dash, owner: Boolean = false, address: String = dash.mac()) =
            P2pController.canReleaseGroup(request, owner, "test", dash.name(), address)
        assertTrue(canRelease())
        assertFalse(canRelease(request = null))
        assertFalse(canRelease(owner = true))
        assertFalse(canRelease(address = "02:00:00:00:00:02"))
    }
}
