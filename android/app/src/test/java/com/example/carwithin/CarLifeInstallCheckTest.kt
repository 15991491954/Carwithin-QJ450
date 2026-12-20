package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLifeInstallCheckTest {
    @Test
    fun missingReminderWaitsForDetectionAndRequiresASupportedHost() {
        assertFalse(isCarLifeMissing(checked = false, installed = emptyList()))
        assertTrue(isCarLifeMissing(checked = true, installed = emptyList()))
        assertFalse(isCarLifeMissing(checked = true, installed = listOf(LocalCarLifeHost.OPPO)))
        assertFalse(isCarLifeMissing(checked = true, installed = listOf(LocalCarLifeHost.XIAOMI)))
        assertFalse(isCarLifeMissing(checked = true, installed = listOf(LocalCarLifeHost.VIVO_JOVI)))
        assertFalse(isCarLifeMissing(checked = true, installed = listOf(LocalCarLifeHost.BAIDU_CARLIFE)))
        assertFalse(isCarLifeMissing(checked = true, installed = listOf(LocalCarLifeHost.HONOR)))
    }

    @Test
    fun honorAdapterAloneIsStillTreatedAsMissingSamePhoneCarLife() {
        val adapterOnly = setOf("com.baidu.carlife.honor")
        val installed = LocalCarLifeHost.installed(adapterOnly::contains)

        assertTrue(installed.isEmpty())
        assertTrue(isCarLifeMissing(checked = true, installed = installed))
        assertTrue(LocalCarLifeHost.honorAdapterNeedsSeparateHost(adapterOnly::contains))
    }

    @Test
    fun downloadEntryPointsToBaiduCarLifeSite() {
        assertEquals("https://carlife.baidu.com/", LocalCarLifeHost.DOWNLOAD_URL)
    }
}
