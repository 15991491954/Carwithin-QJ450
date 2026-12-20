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
    fun storeEntrySearchesAppStoreWithoutOpeningWebsite() {
        assertEquals("market://search?q=CarLife", CarLifeStore.SEARCH_URI)
        assertFalse(CarLifeStore.SEARCH_URI.startsWith("http"))
        assertTrue("com.xiaomi.market" in CarLifeStore.STORE_PACKAGES)
        assertTrue("com.heytap.market" in CarLifeStore.STORE_PACKAGES)
        assertTrue("com.bbk.appstore" in CarLifeStore.STORE_PACKAGES)
        assertTrue("com.huawei.appmarket" in CarLifeStore.STORE_PACKAGES)
        assertTrue("com.android.vending" in CarLifeStore.STORE_PACKAGES)
    }
}
