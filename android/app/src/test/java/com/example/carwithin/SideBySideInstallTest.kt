package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 与原作者版本（com.xmz28.carwithin）在同一台手机上并存：
 * 安装包名、日志文件名必须不同；发给仪表的包名必须与以前完全一致。
 */
class SideBySideInstallTest {
    private val originalPackage = "com.xmz28.carwithin"

    @Test
    fun installedPackageDiffersFromOriginalApp() {
        assertEquals("com.carwithin.dev", BuildConfig.APPLICATION_ID)
        assertNotEquals(originalPackage, BuildConfig.APPLICATION_ID)
    }

    @Test
    fun logFileNamesDifferFromOriginalApp() {
        assertEquals("carwithin-dev-2026-12-13.log", DiagnosticLog.dailyFileName("2026-12-13"))
        assertEquals("CarWithinDev-logs-20261213-143000.zip", DiagnosticLog.exportFileName("20261213-143000"))
    }

    @Test
    fun instrumentStillSeesOriginalPackageName() {
        assertEquals(originalPackage, TailingConnection.INSTRUMENT_PACKAGE)
        val generic = StreamProfile.easyConn(800, 480, 30, 3_000_000, StreamProfile.Transport.EASYCONN_TCP)
        assertEquals(originalPackage, TailingConnection.instrumentPackage(generic))
        assertEquals("com.qianjiang.ranyoumotorcycle",
            TailingConnection.instrumentPackage(StreamProfile.easyConnQianjiang(800, 480, 30, 3_000_000)))
    }
}
