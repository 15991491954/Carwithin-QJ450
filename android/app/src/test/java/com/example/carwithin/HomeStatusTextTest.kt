package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStatusTextTest {
    @Test
    fun instrumentStatusNamesEachConnectionStageClearly() {
        assertEquals("正在连接仪表", instrumentStatusText(connecting = true, connected = false, outputRunning = false))
        assertEquals("尚未连接仪表", instrumentStatusText(connecting = false, connected = false, outputRunning = false))
        assertEquals("仪表已连接", instrumentStatusText(connecting = false, connected = true, outputRunning = false))
        assertEquals("仪表投屏中", instrumentStatusText(connecting = false, connected = true, outputRunning = true))
        assertEquals("尚未连接仪表", instrumentStatusText(connecting = false, connected = false, outputRunning = true))
    }

    @Test
    fun modelSearchFiltersByBrandOrModelWithoutAddingHistory() {
        val brands = listOf("九号" to listOf("九号五寸", "九号七寸"), "钱江" to listOf("赛450", "SRT550"))

        assertEquals(listOf("钱江" to listOf("赛450")), filterInstrumentBrands(brands, "赛450"))
        assertEquals(listOf("九号" to listOf("九号五寸", "九号七寸")), filterInstrumentBrands(brands, "九号"))
        assertEquals(brands, filterInstrumentBrands(brands, "  "))
    }

    @Test
    fun movingBatteryFieldKeepsOrderAndIgnoresInvalidPositions() {
        val fields = listOf(BatteryField.CHARGE, BatteryField.VOLTAGE, BatteryField.CURRENT)

        assertEquals(listOf(BatteryField.VOLTAGE, BatteryField.CHARGE, BatteryField.CURRENT),
            moveBatteryField(fields, 0, 1))
        assertEquals(fields, moveBatteryField(fields, -1, 1))
        assertEquals(fields, moveBatteryField(fields, 1, 1))
    }
}
