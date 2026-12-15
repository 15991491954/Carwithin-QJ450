package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsNavigationTest {
    @Test
    fun settingsKeepAcknowledgementsWithoutTheCoffeePage() {
        val pages = checkNotNull(Class.forName("com.example.carwithin.MainActivity\$Page").enumConstants)
            .map { (it as Enum<*>).name }
        assertFalse("Coffee page is still registered", "COFFEE" in pages)
        assertTrue("THANKS" in pages)
        assertTrue("SUPPORT_INFO" in pages)
    }
}
